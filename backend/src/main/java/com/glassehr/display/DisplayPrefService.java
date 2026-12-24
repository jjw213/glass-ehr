package com.glassehr.display;

import com.glassehr.auth.AuthUser;
import com.glassehr.display.DisplayPrefRepository.Pref;
import com.glassehr.display.DisplayPrefRepository.ThemePref;
import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingService;
import java.time.Clock;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 화면 설정(#390): 배경 장면·야간 모드, 테마(#392): 강조색·유리 진하기·글자 크기.
 * <p>적용 순서: 현재 법인이 '회사 디자인으로 고정'이면 회사 값 / 아니면 내 값 → 회사 기본값 → 제품 기본값(노을,
 * application.yml glassehr.design.*). 회사 값은 현재 법인(세션)의 법인 설정, 내 값은 주체 법인 + 로그인 ID 의 행이다.
 * 고정해도 내 행은 지우지 않으므로 고정을 풀면 내 값이 다시 적용된다. 내 행의 각 값이 NULL 이면 그 값만 회사 기본값을 쓴다.
 * <p>내 값은 본인만 읽고 쓴다. 사용자 지원 전환(#199) 중에는 대상자의 개인 값을 읽지 않고(회사 값만) 바꿀 수도 없다.
 * <p>상태색(정상·주의·초과 등)은 뜻이 있으므로 테마로 바꾸지 않는다. 테마는 강조색(--accent)·유리·글자 크기만.
 */
@Service
public class DisplayPrefService {

    /** 법인 설정 DESIGN_SCENE 값(0·1·2) 순서. */
    static final List<String> SCENES = List.of("sunset", "dawn", "night");
    /** 법인 설정 DESIGN_GLASS 값(0·1·2) 순서. */
    static final List<String> GLASS = List.of("clear", "normal", "strong");
    /** 법인 설정 DESIGN_FONT_SIZE 값(0·1) 순서. */
    static final List<String> FONT_SIZES = List.of("normal", "large");
    /**
     * 개인이 고를 수 있는 강조색(프론트 api/display.ts ACCENTS 와 같은 목록). 회사는 법인 설정으로 아무 색이나 넣을 수 있고,
     * 강조색 위 글자색(흰색·검정)은 화면이 대비를 계산해 고른다.
     */
    static final List<String> ACCENTS = List.of(
            "#ff7a2f", "#f43f5e", "#ec4899", "#a855f7", "#3b82f6", "#06b6d4", "#10b981", "#eab308");

    /** 테마. accent = #rrggbb(소문자), glass = clear·normal·strong, fontSize = normal·large. */
    public record Theme(String accent, String glass, String fontSize) {
    }

    /**
     * 적용할 화면 설정.
     *
     * @param locked       회사가 디자인을 고정했나(설정 화면에 "회사에서 정한 디자인을 쓰고 있어요")
     * @param editable     지금 세션에서 바꿀 수 있나(고정·지원 전환이면 false)
     * @param theme        적용할 테마
     * @param companyTheme 회사 기본 테마('기본값으로' 미리 보기)
     * @param photo        적용할 배경 사진(#391, 없으면 null)
     * @param savedTheme   내 행에 저장된 테마 값 그대로(값이 null 이면 회사 기본값 따름, 행이 없거나 셋 다 null 이거나 고정·지원 중이면 null).
     *                     표시값이 회사 기본값과 같아도 '기본값으로'(셋 다 null) 저장이 필요한지 화면이 알 수 있게 준다.
     */
    public record DisplayView(String scene, boolean night, boolean locked, boolean editable, Theme theme,
            Theme companyTheme, BackgroundPhotoService.PhotoRef photo, ThemeRequest savedTheme) {

        /** 배경 사진·저장된 테마 원본 없이(장면·테마만). */
        public DisplayView(String scene, boolean night, boolean locked, boolean editable, Theme theme,
                Theme companyTheme) {
            this(scene, night, locked, editable, theme, companyTheme, null, null);
        }

        DisplayView withPhoto(BackgroundPhotoService.PhotoRef p) {
            return new DisplayView(scene, night, locked, editable, theme, companyTheme, p, savedTheme);
        }
    }

    public record SaveRequest(String scene, Boolean night) {
    }

    /** 테마 저장. 각 값이 null 이면 회사 기본값을 따른다('기본값으로'는 셋 다 null). */
    public record ThemeRequest(String accent, String glass, String fontSize) {
    }

    public static class DisplayException extends RuntimeException {
        private final HttpStatus status;

        DisplayException(HttpStatus status, String message) {
            super(message);
            this.status = status;
        }

        public HttpStatus status() {
            return status;
        }
    }

    private final DisplayPrefRepository repo;
    private final EnterSettingService settings;
    private final Clock clock;

    @Autowired
    public DisplayPrefService(DisplayPrefRepository repo, EnterSettingService settings) {
        this(repo, settings, Clock.systemUTC());
    }

    DisplayPrefService(DisplayPrefRepository repo, EnterSettingService settings, Clock clock) {
        this.repo = repo;
        this.settings = settings;
        this.clock = clock;
    }

    /** 배경 사진(#391). 단위 테스트처럼 없으면 사진 없이 장면만 준다. */
    private BackgroundPhotoService photos;

    @Autowired(required = false)
    void setPhotos(BackgroundPhotoService photos) {
        this.photos = photos;
    }

    /** 적용할 화면 설정. 배경 사진이 있으면 photo 에 담는다(사진을 못 불러오면 화면이 scene 으로 돌아간다). */
    @Transactional(readOnly = true)
    public DisplayView view(AuthUser user) {
        DisplayView v = sceneView(user);
        return photos == null ? v : v.withPhoto(photos.effective(user));
    }

    private DisplayView sceneView(AuthUser user) {
        String enterCd = user.enterCd();
        boolean locked = settings.valueToday(enterCd, EnterSettingKey.DESIGN_PERSONAL_ALLOWED) == 0;
        String companyScene = SCENES.get(settings.valueToday(enterCd, EnterSettingKey.DESIGN_SCENE));
        boolean companyNight = settings.valueToday(enterCd, EnterSettingKey.DESIGN_NIGHT) == 1;
        Theme company = companyTheme(enterCd);
        if (locked || user.support() != null) {
            return new DisplayView(companyScene, companyNight, locked, false, company, company);
        }
        Optional<Pref> mine = repo.find(user.homeEnterCd(), user.loginId());
        String scene = mine.map(Pref::scene).orElse(companyScene);
        boolean night = mine.map(Pref::night).orElse(companyNight);
        Optional<ThemePref> myTheme = repo.findTheme(user.homeEnterCd(), user.loginId());
        Theme theme = myTheme
                .map(t -> new Theme(or(t.accent(), company.accent()), or(t.glass(), company.glass()),
                        or(t.fontSize(), company.fontSize())))
                .orElse(company);
        // 셋 다 null(배경만 저장했거나 '기본값으로')이면 행이 없는 것과 같다.
        ThemeRequest saved = myTheme
                .filter(t -> t.accent() != null || t.glass() != null || t.fontSize() != null)
                .map(t -> new ThemeRequest(t.accent(), t.glass(), t.fontSize())).orElse(null);
        return new DisplayView(scene, night, false, true, theme, company, null, saved);
    }

    @Transactional
    public DisplayView save(AuthUser user, SaveRequest req) {
        checkWritable(user);
        if (req == null || req.scene() == null || !SCENES.contains(req.scene()) || req.night() == null) {
            throw new DisplayException(HttpStatus.BAD_REQUEST, "배경 장면(sunset·dawn·night)과 야간 모드를 보내 주세요");
        }
        checkNotLocked(user);
        repo.save(user.homeEnterCd(), user.loginId(), new Pref(req.scene(), req.night()), clock.instant());
        return view(user);
    }

    @Transactional
    public DisplayView saveTheme(AuthUser user, ThemeRequest req) {
        checkWritable(user);
        if (req == null) {
            throw new DisplayException(HttpStatus.BAD_REQUEST, "테마 값을 보내 주세요");
        }
        String accent = req.accent() == null ? null : req.accent().toLowerCase(Locale.ROOT);
        if (accent != null && !ACCENTS.contains(accent)) {
            throw new DisplayException(HttpStatus.BAD_REQUEST, "강조색은 정해 둔 색 중에서 골라 주세요");
        }
        if (req.glass() != null && !GLASS.contains(req.glass())) {
            throw new DisplayException(HttpStatus.BAD_REQUEST, "유리 진하기는 clear·normal·strong 중 하나예요");
        }
        if (req.fontSize() != null && !FONT_SIZES.contains(req.fontSize())) {
            throw new DisplayException(HttpStatus.BAD_REQUEST, "글자 크기는 normal·large 중 하나예요");
        }
        checkNotLocked(user);
        repo.saveTheme(user.homeEnterCd(), user.loginId(), new ThemePref(accent, req.glass(), req.fontSize()),
                clock.instant());
        return view(user);
    }

    private Theme companyTheme(String enterCd) {
        int rgb = settings.valueToday(enterCd, EnterSettingKey.DESIGN_ACCENT);
        return new Theme(String.format("#%06x", rgb & 0xFFFFFF),
                GLASS.get(settings.valueToday(enterCd, EnterSettingKey.DESIGN_GLASS)),
                FONT_SIZES.get(settings.valueToday(enterCd, EnterSettingKey.DESIGN_FONT_SIZE)));
    }

    private static void checkWritable(AuthUser user) {
        if (user.support() != null) {
            // 컨트롤러의 @BlockedDuringSupport 가 먼저 막는다. 서비스를 직접 부르는 경로도 막는다.
            throw new DisplayException(HttpStatus.FORBIDDEN, "사용자 지원 중에는 화면 설정을 바꿀 수 없어요");
        }
    }

    private void checkNotLocked(AuthUser user) {
        if (settings.valueToday(user.enterCd(), EnterSettingKey.DESIGN_PERSONAL_ALLOWED) == 0) {
            throw new DisplayException(HttpStatus.CONFLICT, "회사에서 정한 디자인을 쓰고 있어요");
        }
    }

    private static String or(String mine, String company) {
        return mine != null ? mine : company;
    }
}
