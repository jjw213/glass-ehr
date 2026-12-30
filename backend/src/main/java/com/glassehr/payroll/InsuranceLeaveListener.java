package com.glassehr.payroll;

import com.glassehr.appointment.AppointmentService.LeaveConfirmed;
import com.glassehr.tenant.EnterCompanyGate;
import com.glassehr.tenant.TenantModuleResolver;
import com.glassehr.tenant.TenantModules;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

@Component
record InsuranceLeaveListener(EnterCompanyGate companies, TenantModuleResolver modules, InsuranceLeaveService leaves) {
    @EventListener
    public void confirmed(LeaveConfirmed event) {
        String tenant = companies.tenantOf(event.appointment().enterCd());
        if (tenant != null && modules.enabledModules(tenant).contains(TenantModules.PAYROLL)) {
            leaves.onAppointmentConfirmed(event.appointment(), event.actor());
        }
    }
}
