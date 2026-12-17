package com.glassehr.attendance;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.glassehr.auth.TestAuth;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/** 일별 근로시간 집계 API. 날짜는 가짜 값(2099년). 기본 요청자는 인사담당(hr1). */
@WebMvcTest(WorkHoursController.class)
@Import(TestAuth.class)
class WorkHoursControllerTest {

    private static final LocalDate MON = LocalDate.of(2099, 3, 2);

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private WorkHoursService service;

    @MockitoBean
    private DailySummaryBoardService board;

    @Test
    void 인사담당은_재계산하고_요청자를_계산자로_남긴다() throws Exception {
        when(service.recalculate("C001", 1L, MON, MON, "hr1")).thenReturn(List.of());
        mvc.perform(post("/api/attendance/daily-summaries/recalculate").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"empId\":1,\"from\":\"2099-03-02\",\"to\":\"2099-03-02\"}"))
                .andExpect(status().isOk());
        verify(service).recalculate(eq("C001"), eq(1L), eq(MON), eq(MON), eq("hr1"));
    }

    @Test
    void 인사담당은_집계를_조회한다() throws Exception {
        when(service.find("C001", 1L, MON, MON.plusDays(6))).thenReturn(List.of());
        mvc.perform(get("/api/attendance/daily-summaries").param("empId", "1")
                        .param("from", "2099-03-02").param("to", "2099-03-08"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isArray());
    }

    @Test
    void 일반_사원은_재계산도_조회도_못_한다() throws Exception {
        mvc.perform(post("/api/attendance/daily-summaries/recalculate").header("X-Actor-Id", "emp1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"empId\":1,\"from\":\"2099-03-02\",\"to\":\"2099-03-02\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/attendance/daily-summaries").header("X-Actor-Id", "emp1").param("empId", "1")
                        .param("from", "2099-03-02").param("to", "2099-03-08"))
                .andExpect(status().isForbidden());
    }

    private static final DailySummaryBoardService.BulkResult BULK =
            new DailySummaryBoardService.BulkResult(2, 1, 0, 1, List.of(), List.of(), List.of(YearMonth.of(2099, 2)));

    @Test
    void 전체_일괄_재계산은_사원_목록_없이_세션_법인으로_부른다() throws Exception {
        when(board.recalculateBulk("C001", null, MON, MON.plusDays(6), "hr1")).thenReturn(BULK);
        mvc.perform(post("/api/attendance/daily-summaries/recalculate-bulk").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"target\":\"ALL\",\"empIds\":[9],\"from\":\"2099-03-02\",\"to\":\"2099-03-08\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.processed").value(1))
                .andExpect(jsonPath("$.skipped").value(1))
                .andExpect(jsonPath("$.skippedMonths[0]").value("2099-02"));
        verify(board).recalculateBulk(eq("C001"), isNull(), eq(MON), eq(MON.plusDays(6)), eq("hr1"));
    }

    @Test
    void 선택_사원_일괄_재계산() throws Exception {
        when(board.recalculateBulk("C001", List.of(1L, 2L), MON, MON, "hr1")).thenReturn(BULK);
        mvc.perform(post("/api/attendance/daily-summaries/recalculate-bulk").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"target\":\"SELECTED\",\"empIds\":[1,2],\"from\":\"2099-03-02\",\"to\":\"2099-03-02\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.targets").value(2));
        verify(board).recalculateBulk("C001", List.of(1L, 2L), MON, MON, "hr1");
    }

    @Test
    void 다른_법인_사원을_고르면_404() throws Exception {
        when(board.recalculateBulk("C001", List.of(77L), MON, MON, "hr1"))
                .thenThrow(AttendanceException.notFound("사원이 없어요: 77"));
        mvc.perform(post("/api/attendance/daily-summaries/recalculate-bulk").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"target\":\"SELECTED\",\"empIds\":[77],\"from\":\"2099-03-02\",\"to\":\"2099-03-02\"}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void 대상이_빠지면_400() throws Exception {
        mvc.perform(post("/api/attendance/daily-summaries/recalculate-bulk").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"from\":\"2099-03-02\",\"to\":\"2099-03-02\"}"))
                .andExpect(status().isBadRequest());
        verify(board, never()).recalculateBulk(anyString(), any(), any(), any(), anyString());
    }

    @Test
    void 집계_화면_조회와_엑셀() throws Exception {
        when(board.board("C001", MON, MON.plusDays(6), 10L, false, "가짜"))
                .thenReturn(new DailySummaryBoardService.Board(MON, MON.plusDays(6), List.of(), List.of(), List.of()));
        mvc.perform(get("/api/attendance/daily-summaries/board").param("from", "2099-03-02").param("to", "2099-03-08")
                        .param("deptId", "10").param("includeSub", "false").param("q", "가짜"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.employees").isArray());
        when(board.export("C001", MON, MON.plusDays(6), null, true, null))
                .thenReturn(new DailySummaryBoardService.Export("work-summary.csv", "﻿사번\r\n", List.of(1L)));
        mvc.perform(get("/api/attendance/daily-summaries/board/export").param("from", "2099-03-02")
                        .param("to", "2099-03-08"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.containsString("work-summary.csv")));
    }

    @Test
    void 일반_사원은_집계_화면도_일괄_재계산도_못_한다() throws Exception {
        mvc.perform(get("/api/attendance/daily-summaries/board").header("X-Actor-Id", "emp1")
                        .param("from", "2099-03-02").param("to", "2099-03-08"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/attendance/daily-summaries/board/export").header("X-Actor-Id", "emp1")
                        .param("from", "2099-03-02").param("to", "2099-03-08"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/attendance/daily-summaries/recalculate-bulk").header("X-Actor-Id", "emp1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"target\":\"ALL\",\"from\":\"2099-03-02\",\"to\":\"2099-03-02\"}"))
                .andExpect(status().isForbidden());
        verify(board, never()).recalculateBulk(anyString(), any(), any(), any(), anyString());
    }

    @Test
    void 기간이_빠지면_400() throws Exception {
        mvc.perform(post("/api/attendance/daily-summaries/recalculate").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"empId\":1}"))
                .andExpect(status().isBadRequest());
    }
}
