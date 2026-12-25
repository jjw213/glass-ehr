import { useEffect, useRef } from 'react';
import type { Map as LeafletMap } from 'leaflet';
import 'leaflet/dist/leaflet.css';

/**
 * 타각 위치 지도(#448). 회사 설정 '타각 위치 지도 표시'가 켜진 법인에서, 좌표 원문을 연 뒤에만 그린다.
 * OpenStreetMap 타일(키 없음)을 쓰므로 지도를 그리는 순간 타일 요청에 좌표 근처 위치가 OSM 서버로 간다 — 설정이 꺼져 있으면
 * 이 부품을 아예 그리지 않는다. Leaflet 은 지도를 그릴 때만 불러온다(근태 화면 첫 로딩을 무겁게 하지 않음).
 */

export interface SiteCircle { latitude: number; longitude: number; radiusM: number }

/** OSM 타일 사용 정책: 출처 표기(© OpenStreetMap contributors, 저작권 페이지 링크) 필수. */
export const OSM_TILE_URL = 'https://tile.openstreetmap.org/{z}/{x}/{y}.png';
export const OSM_ATTRIBUTION = '&copy; <a href="https://www.openstreetmap.org/copyright" target="_blank" rel="noopener noreferrer">OpenStreetMap</a> 기여자';

const fixed = (n: number) => n.toFixed(6);

/** 카카오맵에서 열기(새 탭). 카카오맵 URL 'link/map/이름,위도,경도' 형식. */
export const kakaoMapUrl = (lat: number, lng: number) =>
  `https://map.kakao.com/link/map/${encodeURIComponent('타각 위치')},${fixed(lat)},${fixed(lng)}`;

/** 웹 메르카토르(EPSG:3857) 지구 반지름(m). */
const MERCATOR_R = 6378137;

/** 경위도(WGS84) → EPSG:3857 x·y(m). 네이버 지도 URL 의 중심 좌표는 경위도가 아니라 이 투영 좌표다. */
export const toWebMercator = (lat: number, lng: number) => ({
  x: (MERCATOR_R * lng * Math.PI) / 180,
  y: MERCATOR_R * Math.log(Math.tan(Math.PI / 4 + (lat * Math.PI) / 360)),
});

/** 네이버 지도에서 열기(새 탭). 'c=x,y,확대,…'(EPSG:3857) 형식으로 그 지점을 가운데 둔다. */
export const naverMapUrl = (lat: number, lng: number) => {
  const { x, y } = toWebMercator(lat, lng);
  return `https://map.naver.com/p?c=${x.toFixed(2)},${y.toFixed(2)},17,0,0,0,dh`;
};

export function PunchLocationMap({ latitude, longitude, accuracyM, site }: {
  latitude: number; longitude: number; accuracyM: number | null; site: SiteCircle | null;
}) {
  const ref = useRef<HTMLDivElement>(null);
  const siteLat = site?.latitude;
  const siteLng = site?.longitude;
  const siteRadius = site?.radiusM;

  useEffect(() => {
    let map: LeafletMap | null = null;
    let cancelled = false;
    void import('leaflet').then((mod) => {
      const L = mod.default ?? mod;
      if (cancelled || !ref.current) return;
      const here = L.latLng(latitude, longitude);
      // 보여 줄 범위: 타각 위치(정확도 원)와 사업장 반경 원이 모두 들어가게
      const bounds = L.latLngBounds([here, here]);
      if (accuracyM) bounds.extend(here.toBounds(accuracyM * 2));
      const center = siteLat != null && siteLng != null && siteRadius != null ? L.latLng(siteLat, siteLng) : null;
      if (center && siteRadius != null) bounds.extend(center.toBounds(siteRadius * 2));
      map = L.map(ref.current, { scrollWheelZoom: false });
      map.fitBounds(bounds, { padding: [24, 24], maxZoom: 17 });
      L.tileLayer(OSM_TILE_URL, { maxZoom: 19, attribution: OSM_ATTRIBUTION }).addTo(map);
      if (center && siteRadius != null) {
        L.circle(center, { radius: siteRadius, color: '#3b82f6', weight: 2, dashArray: '6 4', fillOpacity: 0.08 })
          .bindTooltip(`사업장 허용 반경 ${siteRadius}m`).addTo(map);
        L.circleMarker(center, { radius: 4, color: '#3b82f6', fillOpacity: 1 }).bindTooltip('사업장 기준점').addTo(map);
      }
      if (accuracyM) {
        L.circle(here, { radius: accuracyM, color: '#f97316', weight: 1, fillOpacity: 0.15 }).bindTooltip(`정확도 ±${accuracyM}m`).addTo(map);
      }
      L.circleMarker(here, { radius: 7, color: '#ffffff', weight: 2, fillColor: '#f97316', fillOpacity: 1 }).bindTooltip('타각 위치').addTo(map);
    });
    return () => { cancelled = true; map?.remove(); };
  }, [latitude, longitude, accuracyM, siteLat, siteLng, siteRadius]);

  return <div ref={ref} className="att-punch-map" role="img" aria-label="타각 위치 지도" />;
}
