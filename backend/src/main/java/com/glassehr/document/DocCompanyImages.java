package com.glassehr.document;

import com.glassehr.document.DocTemplateEngine.ImageMark;
import com.glassehr.tenant.EnterImageService;
import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingService;
import java.time.LocalDate;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 문서에 넣을 법인 로고·직인(#371). 법인 설정의 문서 종류별 표시 여부(발급일 기준)와 셀프 발급 직인 포함 여부를 보고,
 * 등록된 이미지(#370, 서버가 다시 인코딩한 PNG·JPEG)만 넣는다. 이미지가 없거나 끈 칸은 넣지 않는다(양식에서 빈 자리).
 * 발급본은 PDF 를 통째로 보관하므로 나중에 이미지를 바꿔도 과거 발급본은 발급 당시 이미지 그대로다.
 */
@Component
public class DocCompanyImages implements DocumentService.CompanyImages {

    private final EnterImageService images;
    private final EnterSettingService settings;

    public DocCompanyImages(EnterImageService images, EnterSettingService settings) {
        this.images = images;
        this.settings = settings;
    }

    @Override
    public Map<String, ImageMark> of(String enterCd, DocKind kind, boolean selfIssued, LocalDate date) {
        Map<String, ImageMark> out = new HashMap<>();
        if (on(enterCd, kind.logoSetting(), date)) {
            put(out, "logo", enterCd, EnterImageService.Kind.LOGO);
        }
        if (on(enterCd, kind.sealSetting(), date)
                && (!selfIssued || on(enterCd, EnterSettingKey.DOC_SEAL_SELF_ISSUE, date))) {
            put(out, "seal", enterCd, EnterImageService.Kind.SEAL);
        }
        return out;
    }

    private boolean on(String enterCd, EnterSettingKey key, LocalDate date) {
        return key != null && settings.value(enterCd, key, date) == 1;
    }

    private void put(Map<String, ImageMark> out, String slot, String enterCd, EnterImageService.Kind kind) {
        images.find(enterCd, kind).ifPresent(c -> out.put(slot,
                new ImageMark(c.mimeType(), Base64.getEncoder().encodeToString(c.bytes()))));
    }
}
