package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.BlockedDuringSupport;
import com.glassehr.auth.Permission;
import com.glassehr.auth.PrivacyAccessLog.Action;
import com.glassehr.auth.PrivacyAccessLog.Item;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.auth.PrivacyAudit;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.ops.TenantExportZip;
import com.glassehr.tenant.TenantModules;
import java.time.YearMonth;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

@RestController
@Screen("payRuns")
@RequiresModule(TenantModules.PAYROLL)
public class PayArchiveController {
    private static final String PATH = "/api/pay-runs/archive";
    private final PayRunService runs;
    private final PayLedgerService ledger;
    private final PaySlipService slips;
    private final PrivacyAccessLogger log;

    public PayArchiveController(PayRunService runs, PayLedgerService ledger, PaySlipService slips, PrivacyAccessLogger log) {
        this.runs = runs;
        this.ledger = ledger;
        this.slips = slips;
        this.log = log;
    }

    @GetMapping(PATH)
    @RequiresModule(value = TenantModules.PAYROLL, payrollArchive = true)
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PrivacyAudit(item = Item.PAY_INFO, action = Action.DOWNLOAD)
    public ResponseEntity<StreamingResponseBody> archive(@RequestParam YearMonth from, @RequestParam YearMonth to,
            AuthUser user) {
        var selected = runs.list(user, from, to).stream().filter(PayLedgerService::finalStage).toList();
        if (selected.isEmpty()) throw PayrollInputException.notFound("기간 안에 확정된 급여대장이 없어요");
        String password = TenantExportZip.newPassword();
        // MVC 비동기 실행기에서 차수별로 만들고 PDF 한 장씩 암호화해 보낸다. 파일·암호는 저장하지 않는다.
        StreamingResponseBody body = out -> {
            try (var zip = new TenantExportZip(password, out)) {
                for (var run : selected) {
                    var book = ledger.ledger(user, run.runId(), null, null, true);
                    log.logEach(user, book.rows().stream().map(PayLedgerService.Row::empId).toList(),
                            Item.PAY_INFO, Action.DOWNLOAD, PATH + "/" + run.runId());
                    String dir = run.payMonth() + "/" + run.runId() + "/";
                    zip.put(dir + "ledger.xlsx", PayLedgerXlsx.render(book));
                    slips.exportPublished(user, run.runId(), book.confirmNo(),
                            (emp, pdf) -> zip.put(dir + "payslip-" + emp + ".pdf", pdf));
                }
            }
        };
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header("X-Archive-Password", password)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename("payroll-" + from + "-" + to + ".zip").build().toString())
                .contentType(MediaType.parseMediaType("application/zip")).body(body);
    }
}
