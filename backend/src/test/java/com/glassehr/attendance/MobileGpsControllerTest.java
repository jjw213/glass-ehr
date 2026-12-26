package com.glassehr.attendance;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.glassehr.attendance.MobileGpsService.ConsentView;
import com.glassehr.attendance.MobileGpsService.GeofenceList;
import com.glassehr.attendance.MobileGpsStore.Retention;
import com.glassehr.auth.TestAuth;
import com.glassehr.auth.TestAuthUsers;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/** 위치정보 동의·사업장 기준점 API 권한(#73). */
@WebMvcTest(MobileGpsController.class)
@Import(TestAuth.class)
class MobileGpsControllerTest {

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private MobileGpsService service;

    @Test
    void 사원은_본인_동의만_하고_사업장_기준점은_못_본다() throws Exception {
        when(service.setConsent(eq(TestAuthUsers.C001), eq(TestAuthUsers.EMP_EMP), eq(true), eq("v1"), any()))
                .thenReturn(new ConsentView("v1", "문안", true, null, List.of(), null));
        mvc.perform(post("/api/attendance/location-consent").header("X-Actor-Id", "emp1")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"agree\":true,\"version\":\"v1\",\"empId\":100}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.agreed").value(true));
        mvc.perform(post("/api/attendance/location-consent").header("X-Actor-Id", "emp1")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/attendance/geofences").header("X-Actor-Id", "emp1")).andExpect(status().isForbidden());
        mvc.perform(post("/api/attendance/geofences").header("X-Actor-Id", "emp1")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"siteCode\":\"S01\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/attendance/geofences/retention").header("X-Actor-Id", "emp1")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"coordRetentionDays\":1}"))
                .andExpect(status().isForbidden());
        verify(service, never()).saveGeofence(any(), any());
        verify(service, never()).setConsent(any(), eq(100L), anyBoolean(), any(), any());
    }

    @Test
    void 담당자는_사업장_기준점을_본다() throws Exception {
        when(service.geofences(any())).thenReturn(new GeofenceList(LocalDate.of(2099, 3, 2), 200, List.of(), List.of(),
                new Retention(30, 3, false)));
        mvc.perform(get("/api/attendance/geofences")).andExpect(status().isOk())
                .andExpect(jsonPath("$.defaultRadiusM").value(200))
                .andExpect(jsonPath("$.retention.coordRetentionDays").value(30));
    }
}
