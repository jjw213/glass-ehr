package com.glassehr.display;

import com.glassehr.auth.AuthUser;
import com.glassehr.display.DisplayPrefRepository.Pref;
import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingService;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 화면 설정(#390): 배경 장면·야간 모드.
 * <p>적용 순서: 현재 법인이 '회사 디자인으로 고정'이면 회사 값 / 아니면 내 값 → 회사 기본값 → 제품 기본값(노을,
 * application.yml glassehr.design.*). 회사 값은 현재 법인(세션)의 법인 설정, 내 값은 주체 법인 + 로그인 ID 의 행이다.
 * 고정해도 내 행은 지우지 않으므로 고정을 풀면 내 값이 다시 적용된다.
 * <p>내 값은 본인만 읽고 쓴다. 사용자 지원 전환(#199) 중에는 대상자의 개인 값을 읽지 않고(회사 값만) 바꿀 수도 없다.
 */
@Service
public class DisplayPrefService {

    /** 법인 설정 DESIGN_SCENE 값(0·1·2) 순서. */
    static final List<String> SCENES = List.of("sunset", "dawn", "night");

    /**
     * 적용할 화면 설정.
     *
     * @param locked   회사가 디자인을 고정했나(설정 화면에 "회사에서 정한 디자인을 쓰고 있어요")
     * @param editable 지금 세션에서 바꿀 수 있나(고정·지원 전환이면 false)
     */
    public record DisplayView(String scene, boolean night, boolean locked, boolean editable,
            BackgroundPhotoService.PhotoRef photo) {

        /** 배경 사진 없이(장면만). */
        public DisplayView(String scene, boolean night, boolean locked, boolean editable) {
            this(scene, night, locked, editable, null);
        }

        DisplayView withPhoto(BackgroundPhotoService.PhotoRef p) {
            return new DisplayView(scene, night, locked, editable, p);
        }
    }

    public record SaveRequest(String scene, Boolean night) {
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
        if (locked || user.support() != null) {
            return new DisplayView(companyScene, companyNight, locked, false);
        }
        Optional<Pref> mine = repo.find(user.homeEnterCd(), user.loginId());
        return mine.map(p -> new DisplayView(p.scene(), p.night(), false, true))
                .orElseGet(() -> new DisplayView(companyScene, companyNight, false, true));
    }

    @Transactional
    public DisplayView save(AuthUser user, SaveRequest req) {
        if (user.support() != null) {
            // 컨트롤러의 @BlockedDuringSupport 가 먼저 막는다. 서비스를 직접 부르는 경로도 막는다.
            throw new DisplayException(HttpStatus.FORBIDDEN, "사용자 지원 중에는 화면 설정을 바꿀 수 없어요");
        }
        if (req == null || req.scene() == null || !SCENES.contains(req.scene()) || req.night() == null) {
            throw new DisplayException(HttpStatus.BAD_REQUEST, "배경 장면(sunset·dawn·night)과 야간 모드를 보내 주세요");
        }
        if (settings.valueToday(user.enterCd(), EnterSettingKey.DESIGN_PERSONAL_ALLOWED) == 0) {
            throw new DisplayException(HttpStatus.CONFLICT, "회사에서 정한 디자인을 쓰고 있어요");
        }
        repo.save(user.homeEnterCd(), user.loginId(), new Pref(req.scene(), req.night()), clock.instant());
        return view(user);
    }
}
