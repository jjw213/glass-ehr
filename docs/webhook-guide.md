# 웹훅 받는 쪽 안내 (#204)

## 등록
- 그룹 관리자(API 키 관리 권한)가 `POST /api/admin/webhooks` 에 `{ "url": "https://...", "events": ["employee.updated", ...] }` 로 등록한다.
- 주소는 **https 만**. localhost·사설 IP(10/8, 172.16/12, 192.168/16)·루프백·링크 로컬(169.254/16, 클라우드 메타데이터)·CGNAT·IPv6 ULA 로 풀리는 주소는 등록·전송 모두 거부한다. 리디렉트는 따라가지 않는다.
- 응답의 `secret`(서명 비밀값)은 **이 응답에서만** 보인다. 잃어버리면 해지하고 다시 등록한다.

## 이벤트
`employee.created` `employee.updated` `employee.retired` `appointment.created` `appointment.updated`
`appointment.confirmed` `appointment.cancelled` `leave.requested` `leave.approved` `leave.rejected` `leave.cancelled`
(휴가 = 육아휴직·가족돌봄휴직·육아기 단축근무 신청). 모듈 구독이 꺼진 이벤트는 보내지 않는다.

## 본문
```json
{"id":"<이벤트 UUID>","type":"employee.updated","occurredAt":"2026-12-03T09:00+09:00","enterCd":"C001",
 "data":{"id":7,"empId":7,"changedFields":["address"]}}
```
ID 와 바뀐 항목 **이름**만 담는다. 값(이름·주소 등 개인정보)은 Open API(`/open-api/v1/...`, API 키)로 조회한다.

## 헤더와 서명 검증
- `X-GlassHR-Event`: 이벤트 종류, `X-GlassHR-Delivery`: 이벤트 ID(중복 수신 제거용)
- `X-GlassHR-Signature: t=<유닉스 초>,v1=<HMAC-SHA256(secret, t + "." + 본문) 16진수>`

검증 순서(예제 코드: `backend/src/main/java/com/glassehr/webhook/WebhookSignature.java` 의 `verify`, 테스트 `WebhookSignatureTest`):
1. 헤더에서 `t`, `v1` 을 꺼낸다.
2. `t` 가 지금과 5분 이상 차이 나면 버린다(재생 공격 방지).
3. 받은 본문 바이트 그대로 `t + "." + 본문` 의 HMAC-SHA256 을 계산해 `v1` 과 **상수 시간 비교**한다.

## 재시도
2xx 가 아니거나 연결에 실패하면 1분 × 2^(n-1)(최대 6시간) 뒤 다시 보낸다. 기본 6회 실패하면 FAILED.
전송 기록(`GET /api/admin/webhooks/{id}/deliveries`)에서 보고 `POST .../deliveries/{deliveryId}/resend` 로 수동 재전송할 수 있다.
