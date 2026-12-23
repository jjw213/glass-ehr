package com.glassehr.attendance;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.glassehr.attendance.LeavePromoSettingService.Setting;
import com.glassehr.attendance.LeavePromoSettingService.SettingsView;
import com.glassehr.auth.TestAuth;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/** 연차 사용 촉진 설정 API(#303) 권한·입력 검사. 기본 요청자는 인사담당(hr1), emp1 은 일반 사원. */
@WebMvcTest(LeavePromoSettingController.class)
@Import(TestAuth.class)
class LeavePromoSettingControllerTest {

    private static final String URL = "/api/attendance/annual-leave-promotions/settings";
    private static final String BODY = "{\"effectiveFrom\":\"2099-01-01\",\"enabled\":false,\"underOneYear\":true,"
            + "\"refusalNotice\":true,\"sendMode\":\"AUTO\",\"secondDateRule\":\"EVEN_DRAFT\",\"remindDays\":7}";

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private LeavePromoSettingService service;

    @Test
    void 근태_담당은_설정을_보고_저장한다() throws Exception {
        when(service.view(any())).thenReturn(new SettingsView(Setting.DEFAULT, List.of(), List.of(), List.of(),
                List.of(new LeavePromoSettingService.TemplateOption(11L, "기본 연차 사용 촉진 1차 통지문", true)),
                List.of()));
        mvc.perform(get(URL)).andExpect(status().isOk()).andExpect(jsonPath("$.current.enabled").value(true))
                .andExpect(jsonPath("$.firstTemplates[0].templateId").value(11));
        when(service.save(any(), any())).thenReturn(Setting.DEFAULT);
        mvc.perform(put(URL).contentType(MediaType.APPLICATION_JSON).content(BODY)).andExpect(status().isOk());
        verify(service).save(any(), any());
    }

    @Test
    void 일반_사원은_설정을_보거나_바꾸면_403() throws Exception {
        mvc.perform(get(URL).header("X-Actor-Id", "emp1")).andExpect(status().isForbidden());
        mvc.perform(put(URL).header("X-Actor-Id", "emp1").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isForbidden());
        verify(service, never()).save(any(), any());
    }

    @Test
    void 필수값이_없거나_알림_일수가_범위_밖이면_400() throws Exception {
        mvc.perform(put(URL).contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}"))
                .andExpect(status().isBadRequest());
        mvc.perform(put(URL).contentType(MediaType.APPLICATION_JSON).content(BODY.replace("\"remindDays\":7",
                "\"remindDays\":61"))).andExpect(status().isBadRequest());
        verify(service, never()).save(any(), any());
    }

    @Test
    void 사용할_수_없는_통지문_양식은_400() throws Exception {
        when(service.save(any(), any())).thenThrow(AttendanceException.badRequest("사용할 수 없는 양식"));
        mvc.perform(put(URL).contentType(MediaType.APPLICATION_JSON)
                .content(BODY.replace("}", ",\"firstTemplateId\":999999999}")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("사용할 수 없는 양식"));
    }
}
