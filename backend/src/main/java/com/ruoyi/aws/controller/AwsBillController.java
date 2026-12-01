package com.ruoyi.aws.controller;

import com.ruoyi.auth.security.LoginUser;
import com.ruoyi.aws.controller.AwsStorageConfigController.Data;
import com.ruoyi.aws.domain.AwsValues.*;
import com.ruoyi.aws.dto.MetadataId;
import com.ruoyi.aws.service.AwsBillingService;
import com.ruoyi.aws.service.BillViews;
import com.ruoyi.aws.service.StorageFailure;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/aws/bills")
public class AwsBillController extends MetadataControllerSupport {
    private final AwsBillingService billing;
    private final BillViews views;
    public AwsBillController(AwsBillingService billing,BillViews views) { this.billing=billing; this.views=views; }
    @Override
    StorageFailure missingResource() { return StorageFailure.missingBill(); }

    public record TargetBill(@MetadataId Long billId) {}

    @GetMapping
    @PreAuthorize("@ss.hasPermi('aws:bill:list')")
    public Data<BillViews.Page> list(@RequestParam(required=false) String merchantNo,@RequestParam(required=false) Long projectId,
            @RequestParam(required=false) PeriodType periodType,@RequestParam(required=false) LocalDate periodStart,
            @RequestParam(required=false) LocalDate periodEnd,@RequestParam(name="status",required=false) BillStatus billStatus,
            @RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="20") int pageSize) {
        return new Data<>(views.list(merchantNo,projectId,periodType,periodStart,periodEnd,billStatus,page,pageSize));
    }
    @GetMapping("/{id}")
    @PreAuthorize("@ss.hasPermi('aws:bill:list')")
    public Data<BillViews.Bill> get(@PathVariable long id) { return new Data<>(views.get(id)); }

    @GetMapping("/{id}/details")
    @PreAuthorize("@ss.hasPermi('aws:bill:list')")
    public Data<BillViews.Details> details(@PathVariable long id) { return new Data<>(views.details(id)); }

    @PostMapping("/recalculate")
    @PreAuthorize("@ss.hasPermi('aws:bill:recalculate')")
    public Data<BillViews.Bill> recalculate(@RequestBody TargetBill body,@RequestHeader("Idempotency-Key") String key) {
        return new Data<>(billing.recalculate(requiredId(body.billId()),"user:"+LoginUser.required().userId(),key));
    }
    @PostMapping("/{id}/freeze")
    @PreAuthorize("@ss.hasPermi('aws:bill:freeze')")
    public Data<BillViews.Bill> freeze(@PathVariable long id) {
        return new Data<>(billing.freeze(id,"user:"+LoginUser.required().userId()));
    }
    @GetMapping(value="/{id}/export",produces="text/csv;charset=UTF-8")
    @PreAuthorize("@ss.hasPermi('aws:bill:export')")
    public ResponseEntity<byte[]> export(@PathVariable long id) {
        var bill=views.get(id);
        String csv="estimate,disclaimer,currency,totalAmount,period_type,period_start,period_end\r\n"
                +"true,"+bill.disclaimer()+","+bill.currency()+","+bill.totalAmount()+","+bill.periodType()+","
                +bill.periodStart()+","+bill.periodEnd()+"\r\n";
        return ResponseEntity.ok().header("Content-Disposition","attachment; filename=\"bill-"+id+".csv\"")
                .body(csv.getBytes(StandardCharsets.UTF_8));
    }
}
