package com.glassehr.payroll;

import com.glassehr.employee.EmployeeErrorHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** 급여 이관에서도 사원 일괄 등록과 같은 오류 응답을 사용한다. */
@RestControllerAdvice(assignableTypes = PayOpeningController.class)
public class PayOpeningErrorHandler extends EmployeeErrorHandler {
}
