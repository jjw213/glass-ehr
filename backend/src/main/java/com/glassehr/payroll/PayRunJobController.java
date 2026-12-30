package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.BlockedDuringSupport;
import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.tenant.TenantModules;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/pay-runs")
@RequiresModule(TenantModules.PAYROLL)
@Screen("payRuns")
@BlockedDuringSupport
public class PayRunJobController {
    private final PayRunJobs jobs;

    public PayRunJobController(PayRunJobs jobs) {
        this.jobs = jobs;
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @PostMapping("/{id:[0-9]+}/jobs/{operation}")
    public PayRunJobs.View start(@PathVariable long id, @PathVariable PayRunJobs.Operation operation, AuthUser user) {
        return jobs.start(user, id, operation);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @GetMapping("/jobs")
    public List<PayRunJobs.View> running(AuthUser user) {
        return jobs.running(user);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @GetMapping("/jobs/{jobId}")
    public PayRunJobs.View status(@PathVariable UUID jobId, AuthUser user) {
        return jobs.status(user, jobId);
    }
}
