package com.glassehr.display;

import com.glassehr.auth.AuthUser;
import com.glassehr.display.BackgroundPhotoStore.Meta;
import com.glassehr.tenant.EnterCompanyGate;
import com.glassehr.tenant.EnterImageService.ImageException;
import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingService;
import com.glassehr.webhook.WebhookEvent;
import com.glassehr.webhook.WebhookEventType;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 배경 사진(#391): 회사 앱 배경·로그인 배경, 개인 사진.
 * <p>적용(앱 화면): 회사 디자인 고정(DESIGN_PERSONAL_ALLOWED=0)이거나 사용자 지원 중이면 회사 앱 배경 /
 * 아니면 개인 사진 허용(DESIGN_PHOTO_ALLOWED=1)이고 내가 '내 사진'을 골랐고 사진이 있으면 내 사진 → 회사 앱 배경 → 없음(장면).
 * 회사 배경은 일괄 적용이라 장면을 고른 사용자에게도 보인다. 사진을 못 불러오면 화면이 고른 장면으로 돌아간다.
 * <p>조회: 내 사진은 본인만(세션의 주체 법인+로그인 ID), 회사 사진은 세션 현재 법인 사용자만. 로그인 배경만 로그인 전에
 * 회사 코드로 정한 고객사의 법인일 때 조회한다(비어 있으면 앱 배경을 화면이 흐리게 그린다). 주소에 내용 해시를 넣어
 * 오래 캐시하고, 바꾸면 해시가 달라져 새 주소가 된다.
 * <p>계정 삭제는 FK 가 지우고, 퇴직 처리 때 바로, 비활성화·퇴직일 경과는 매일 정리한다.
 */
@Service
public class BackgroundPhotoService {

    private static final Logger log = LoggerFactory.getLogger(BackgroundPhotoService.class);
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    /** 초점 위치(사진을 화면에 맞춰 자를 때 남길 쪽). */
    static final List<String> FOCUS = List.of("top", "center", "bottom");
    /** 어둡게 하기 최대값(%). 이보다 어두우면 사진이 보이지 않는다. DB 검사(V120)와 같다. 운영 값. */
    static final int MAX_DIM = 90;

    /** 회사 배경 종류. */
    public enum Kind {
        APP, LOGIN;

        static Kind parse(String value) {
            try {
                return Kind.valueOf(value.toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException | NullPointerException e) {
                throw new ImageException(HttpStatus.NOT_FOUND, "없는 배경 종류예요");
            }
        }
    }

    /** 사진 주소(큰 것=PC, 작은 것=휴대폰)와 초점·어둡게 하기. */
    public record PhotoRef(String url, String smallUrl, String focus, int dim) {
    }

    /** 설정 화면의 내 사진 칸. allowed=false 면 올리기 칸을 숨긴다. */
    public record MyView(PhotoRef photo, boolean use, boolean allowed, PhotoRef company, Limits limits) {
    }

    public record CompanyView(PhotoRef app, PhotoRef login, Limits limits) {
    }

    /** 로그인 화면 배경. blur=true 면 로그인 배경이 없어 앱 배경을 흐리게 그린다. */
    public record LoginView(PhotoRef photo, boolean blur) {
    }

    public record Limits(int minDim, int maxDim, long maxBytes, int maxLongSide) {
    }

    private final BackgroundPhotoStore store;
    private final BackgroundPhotoProcessor processor;
    private final EnterSettingService settings;
    private final EnterCompanyGate gate;
    private final int minDim;
    private final Clock clock;

    @Autowired
    public BackgroundPhotoService(BackgroundPhotoStore store, BackgroundPhotoProcessor processor,
            EnterSettingService settings, EnterCompanyGate gate,
            @Value("${glassehr.background-photo.min-dim-pct:65}") int minDim) {
        this(store, processor, settings, gate, minDim, Clock.system(SEOUL));
    }

    BackgroundPhotoService(BackgroundPhotoStore store, BackgroundPhotoProcessor processor, EnterSettingService settings,
            EnterCompanyGate gate, int minDim, Clock clock) {
        this.store = store;
        this.processor = processor;
        this.settings = settings;
        this.gate = gate;
        this.minDim = Math.max(0, Math.min(MAX_DIM, minDim));
        this.clock = clock;
    }

    private Limits limits() {
        return new Limits(minDim, MAX_DIM, processor.maxBytes(), processor.maxLongSide());
    }

    private boolean locked(String enterCd) {
        return settings.valueToday(enterCd, EnterSettingKey.DESIGN_PERSONAL_ALLOWED) == 0;
    }

    /** 지금 세션에서 개인 사진을 올리고 쓸 수 있나. */
    private boolean allowed(AuthUser user) {
        return user.support() == null && !locked(user.enterCd())
                && settings.valueToday(user.enterCd(), EnterSettingKey.DESIGN_PHOTO_ALLOWED) == 1;
    }

    // ---------------------------------------------------------------- 적용

    /** 앱 화면에 깔 사진. 없으면 null(장면). {@link DisplayPrefService#view} 가 부른다. */
    @Transactional(readOnly = true)
    public PhotoRef effective(AuthUser user) {
        if (allowed(user) && Boolean.TRUE.equals(store.photoUse(user.homeEnterCd(), user.loginId()))) {
            Optional<Meta> mine = store.user(user.homeEnterCd(), user.loginId());
            if (mine.isPresent()) {
                return mineRef(mine.get());
            }
        }
        return store.company(user.enterCd(), Kind.APP.name()).map(m -> companyRef(Kind.APP, m)).orElse(null);
    }

    // ---------------------------------------------------------------- 개인

    @Transactional(readOnly = true)
    public MyView my(AuthUser user) {
        boolean allowed = allowed(user);
        PhotoRef company = store.company(user.enterCd(), Kind.APP.name()).map(m -> companyRef(Kind.APP, m)).orElse(null);
        if (user.support() != null) {
            // 지원 중에는 대상자의 개인 사진을 읽지 않는다(#390 과 같음).
            return new MyView(null, false, false, company, limits());
        }
        PhotoRef photo = store.user(user.homeEnterCd(), user.loginId()).map(this::mineRef).orElse(null);
        boolean use = Boolean.TRUE.equals(store.photoUse(user.homeEnterCd(), user.loginId()));
        return new MyView(photo, use, allowed, company, limits());
    }

    /** 올리기·바꾸기(raw 가 있으면) 또는 초점·어둡게 하기만 바꾸기. 올리면 내 사진을 쓰도록 고른다. */
    @Transactional
    public MyView saveMine(AuthUser user, byte[] raw, String focus, Integer dim) {
        requireAllowed(user);
        String f = checkFocus(focus);
        int d = checkDim(dim);
        LocalDateTime now = LocalDateTime.now(clock);
        if (raw == null) {
            if (store.styleUser(user.homeEnterCd(), user.loginId(), f, d, now) == 0) {
                throw new ImageException(HttpStatus.NOT_FOUND, "올린 내 사진이 없어요");
            }
        } else {
            BackgroundPhotoProcessor.Processed p = processor.process(raw);
            store.saveUser(user.homeEnterCd(), user.loginId(), p, sha256(p.large()), f, d, now);
            store.setPhotoUse(user.homeEnterCd(), user.loginId(), true, companyScene(user.enterCd()),
                    settings.valueToday(user.enterCd(), EnterSettingKey.DESIGN_NIGHT) == 1, now);
        }
        return my(user);
    }

    /** '내 사진'을 고르거나(true) 장면으로 돌아간다(false). */
    @Transactional
    public MyView useMine(AuthUser user, Boolean use) {
        if (use == null) {
            throw new ImageException(HttpStatus.BAD_REQUEST, "내 사진 사용 여부를 보내 주세요");
        }
        if (use) {
            requireAllowed(user);
            if (store.user(user.homeEnterCd(), user.loginId()).isEmpty()) {
                throw new ImageException(HttpStatus.NOT_FOUND, "올린 내 사진이 없어요");
            }
        } else if (user.support() != null) {
            throw supportBlocked();
        }
        store.setPhotoUse(user.homeEnterCd(), user.loginId(), use, companyScene(user.enterCd()),
                settings.valueToday(user.enterCd(), EnterSettingKey.DESIGN_NIGHT) == 1, LocalDateTime.now(clock));
        return my(user);
    }

    /** 지우기. 회사가 막았어도 본인 사진은 지울 수 있다. */
    @Transactional
    public MyView deleteMine(AuthUser user) {
        if (user.support() != null) {
            throw supportBlocked();
        }
        if (store.deleteUser(user.homeEnterCd(), user.loginId()) == 0) {
            throw new ImageException(HttpStatus.NOT_FOUND, "올린 내 사진이 없어요");
        }
        if (store.photoUse(user.homeEnterCd(), user.loginId()) != null) {
            store.setPhotoUse(user.homeEnterCd(), user.loginId(), false, null, false, LocalDateTime.now(clock));
        }
        return my(user);
    }

    /** 내 사진 본문. 본인 것만, 해시가 맞을 때만. 지원 중에는 대상자 사진을 주지 않는다. */
    @Transactional(readOnly = true)
    public byte[] myContent(AuthUser user, String sha, boolean small) {
        if (user.support() != null) {
            throw notFound();
        }
        return store.userContent(user.homeEnterCd(), user.loginId(), sha, small).orElseThrow(BackgroundPhotoService::notFound);
    }

    // ---------------------------------------------------------------- 회사

    @Transactional(readOnly = true)
    public CompanyView company(String enterCd) {
        return new CompanyView(store.company(enterCd, Kind.APP.name()).map(m -> companyRef(Kind.APP, m)).orElse(null),
                store.company(enterCd, Kind.LOGIN.name()).map(m -> companyRef(Kind.LOGIN, m)).orElse(null), limits());
    }

    @Transactional
    public CompanyView saveCompany(String enterCd, String kind, byte[] raw, String focus, Integer dim, String actor) {
        Kind k = Kind.parse(kind);
        String f = checkFocus(focus);
        int d = checkDim(dim);
        LocalDateTime now = LocalDateTime.now(clock);
        if (raw == null) {
            if (store.styleCompany(enterCd, k.name(), f, d, actor, now) == 0) {
                throw new ImageException(HttpStatus.NOT_FOUND, "올린 배경 사진이 없어요");
            }
        } else {
            BackgroundPhotoProcessor.Processed p = processor.process(raw);
            store.saveCompany(enterCd, k.name(), p, sha256(p.large()), f, d, actor, now);
        }
        log.info("회사 배경 사진 저장 enter={} kind={} by={} file={}", enterCd, k, actor, raw != null);
        return company(enterCd);
    }

    @Transactional
    public CompanyView deleteCompany(String enterCd, String kind, String actor) {
        Kind k = Kind.parse(kind);
        if (store.deleteCompany(enterCd, k.name()) == 0) {
            throw new ImageException(HttpStatus.NOT_FOUND, "올린 배경 사진이 없어요");
        }
        log.info("회사 배경 사진 지움 enter={} kind={} by={}", enterCd, k, actor);
        return company(enterCd);
    }

    /** 회사 사진 본문. 세션 현재 법인 것만(앱·로그인 모두 그 법인 사용자는 볼 수 있다). */
    @Transactional(readOnly = true)
    public byte[] companyContent(AuthUser user, String kind, String sha, boolean small) {
        Kind k = Kind.parse(kind);
        return store.companyContent(user.enterCd(), k.name(), sha, small).orElseThrow(BackgroundPhotoService::notFound);
    }

    // ---------------------------------------------------------------- 로그인 전

    /**
     * 로그인 화면 배경. 회사 코드(또는 접속 주소)로 정한 고객사의 사용 중 법인일 때만 준다. 고객사가 정해지지 않았거나 다른
     * 고객사 법인이면 빈 값(배경 없음과 구별하지 않는다 — 법인 존재 여부를 알려 주지 않음).
     */
    @Transactional(readOnly = true)
    public Optional<LoginView> login(String tenantId, String enterCd) {
        if (!sameTenant(tenantId, enterCd)) {
            return Optional.empty();
        }
        Optional<Meta> own = store.company(enterCd, Kind.LOGIN.name());
        if (own.isPresent()) {
            return Optional.of(new LoginView(loginRef(enterCd, own.get()), false));
        }
        return store.company(enterCd, Kind.APP.name()).map(m -> new LoginView(loginRef(enterCd, m), true));
    }

    /** 로그인 배경 본문: 로그인 배경, 없으면 앱 배경(흐리게 그릴 원본). 해시가 지금 쓰는 사진과 맞을 때만. */
    @Transactional(readOnly = true)
    public byte[] loginContent(String tenantId, String enterCd, String sha, boolean small) {
        if (!sameTenant(tenantId, enterCd)) {
            throw notFound();
        }
        Kind source = store.company(enterCd, Kind.LOGIN.name()).isPresent() ? Kind.LOGIN : Kind.APP;
        return store.companyContent(enterCd, source.name(), sha, small).orElseThrow(BackgroundPhotoService::notFound);
    }

    private boolean sameTenant(String tenantId, String enterCd) {
        return tenantId != null && enterCd != null && gate.allows(enterCd) && tenantId.equals(gate.tenantOf(enterCd));
    }

    // ---------------------------------------------------------------- 서비스 기본 로그인 배경(#412)

    /** 운영자 콘솔의 기본 로그인 배경 칸. photo 가 null 이면 없음(로그인 화면은 장면). */
    public record ServiceView(PhotoRef photo, Limits limits) {
    }

    @Transactional(readOnly = true)
    public ServiceView service() {
        return new ServiceView(store.service().map(this::serviceRef).orElse(null), limits());
    }

    /**
     * 올리기·바꾸기(raw 가 있으면) 또는 초점·어둡게 하기만 바꾸기. 회사 배경과 같은 처리기·검사를 쓴다.
     * 부르는 쪽(운영자 API)이 운영자 세션을 확인하고 감사 기록을 남긴다. 돌려주는 값은 저장 뒤 내용 해시.
     */
    @Transactional
    public String saveService(byte[] raw, String focus, Integer dim, String actor) {
        String f = checkFocus(focus);
        int d = checkDim(dim);
        LocalDateTime now = LocalDateTime.now(clock);
        if (raw == null) {
            if (store.styleService(f, d, actor, now) == 0) {
                throw new ImageException(HttpStatus.NOT_FOUND, "올린 기본 로그인 배경이 없어요");
            }
            return store.service().map(Meta::sha256).orElse(null);
        }
        BackgroundPhotoProcessor.Processed p = processor.process(raw);
        String sha = sha256(p.large());
        store.saveService(p, sha, f, d, actor, now);
        log.info("서비스 기본 로그인 배경 저장 by={} sha={}", actor, sha);
        return sha;
    }

    /** 지우기. 돌려주는 값은 지운 사진의 내용 해시(감사 기록용). */
    @Transactional
    public String deleteService(String actor) {
        String sha = store.service().map(Meta::sha256)
                .orElseThrow(() -> new ImageException(HttpStatus.NOT_FOUND, "올린 기본 로그인 배경이 없어요"));
        store.deleteService();
        log.info("서비스 기본 로그인 배경 지움 by={} sha={}", actor, sha);
        return sha;
    }

    /** 로그인 전 기본 배경(회사 코드 입력 전·고객사 배경 없음). 고객사 정보는 담지 않는다. 없으면 빈 값(204). */
    @Transactional(readOnly = true)
    public Optional<PhotoRef> serviceLogin() {
        return store.service().map(this::serviceRef);
    }

    /** 기본 배경 본문. 해시가 지금 사진과 맞을 때만(옛 주소는 404). */
    @Transactional(readOnly = true)
    public byte[] serviceContent(String sha, boolean small) {
        return store.serviceContent(sha, small).orElseThrow(BackgroundPhotoService::notFound);
    }

    private PhotoRef serviceRef(Meta m) {
        String base = "/api/auth/default-login-background/" + m.sha256();
        return new PhotoRef(base, base + "?size=small", m.focus(), Math.max(minDim, m.dim()));
    }

    // ---------------------------------------------------------------- 정리

    /** 퇴직 처리하면 그 사원 계정의 개인 사진을 지운다(퇴직 처리와 같은 트랜잭션). */
    @EventListener
    public void onRetired(WebhookEvent event) {
        if (event.type() == WebhookEventType.EMPLOYEE_RETIRED) {
            store.deleteForEmployee(event.enterCd(), event.empId());
        }
    }

    /** 비활성화된 계정·퇴직일이 지난 사원 계정의 개인 사진을 매일 지운다. */
    @Scheduled(cron = "${glassehr.background-photo.cleanup-cron:0 20 3 * * *}", zone = "Asia/Seoul")
    @Transactional
    public void cleanup() {
        int n = store.deleteInactive(LocalDate.now(clock));
        if (n > 0) {
            log.info("비활성·퇴직 계정 개인 배경 사진 {}건 지움", n);
        }
    }

    // ---------------------------------------------------------------- 공통

    private void requireAllowed(AuthUser user) {
        if (user.support() != null) {
            throw supportBlocked();
        }
        if (locked(user.enterCd())) {
            throw new ImageException(HttpStatus.CONFLICT, "회사에서 정한 디자인을 쓰고 있어요");
        }
        if (settings.valueToday(user.enterCd(), EnterSettingKey.DESIGN_PHOTO_ALLOWED) != 1) {
            throw new ImageException(HttpStatus.CONFLICT, "회사에서 배경 장면 선택만 허용했어요");
        }
    }

    private String companyScene(String enterCd) {
        return DisplayPrefService.SCENES.get(settings.valueToday(enterCd, EnterSettingKey.DESIGN_SCENE));
    }

    private String checkFocus(String focus) {
        String f = focus == null ? "center" : focus;
        if (!FOCUS.contains(f)) {
            throw new ImageException(HttpStatus.BAD_REQUEST, "초점 위치는 위·가운데·아래 중에서 골라 주세요");
        }
        return f;
    }

    /** 어둡게 하기는 최소값(흰 글자 대비 4.5:1, application.yml 근거)보다 밝게 할 수 없다. */
    private int checkDim(Integer dim) {
        int d = dim == null ? minDim : dim;
        if (d < minDim || d > MAX_DIM) {
            throw new ImageException(HttpStatus.BAD_REQUEST, "어둡게 하기는 " + minDim + "~" + MAX_DIM + "% 사이로 정해 주세요");
        }
        return d;
    }

    private PhotoRef mineRef(Meta m) {
        String base = "/api/me/background-photo/" + m.sha256();
        return new PhotoRef(base, base + "?size=small", m.focus(), Math.max(minDim, m.dim()));
    }

    private PhotoRef companyRef(Kind k, Meta m) {
        String base = "/api/backgrounds/" + k.name().toLowerCase(Locale.ROOT) + "/" + m.sha256();
        return new PhotoRef(base, base + "?size=small", m.focus(), Math.max(minDim, m.dim()));
    }

    private PhotoRef loginRef(String enterCd, Meta m) {
        String base = "/api/auth/login-background/" + enterCd + "/" + m.sha256();
        return new PhotoRef(base, base + "?size=small", m.focus(), Math.max(minDim, m.dim()));
    }

    private static ImageException notFound() {
        return new ImageException(HttpStatus.NOT_FOUND, "사진을 찾을 수 없어요");
    }

    private static ImageException supportBlocked() {
        return new ImageException(HttpStatus.FORBIDDEN, "사용자 지원 중에는 배경 사진을 바꿀 수 없어요");
    }

    private static String sha256(byte[] b) {
        return com.glassehr.tenant.EnterImageService.sha256(b);
    }
}
