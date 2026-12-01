package com.ruoyi.aws.controller;

import com.ruoyi.auth.security.LoginUser;
import com.ruoyi.aws.controller.AwsStorageConfigController.Data;
import com.ruoyi.aws.service.AwsPriceService;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/aws/price-rules")
public class AwsPriceRuleController extends MetadataControllerSupport {
    private final AwsPriceService prices;
    public AwsPriceRuleController(AwsPriceService prices) { this.prices=prices; }

    @GetMapping
    @PreAuthorize("@ss.hasPermi('aws:price:list')")
    public Data<AwsPriceService.Page> list(@RequestParam(required=false) String region,@RequestParam(required=false) String currency,
            @RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="20") int pageSize) {
        return new Data<>(prices.list(region,currency,page,pageSize));
    }
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("@ss.hasPermi('aws:price:edit')")
    public Data<AwsPriceService.Price> create(@RequestBody AwsPriceService.Write body) {
        return new Data<>(prices.write(null,body,"user:"+LoginUser.required().userId()));
    }
    @PutMapping("/{id}")
    @PreAuthorize("@ss.hasPermi('aws:price:edit')")
    public Data<AwsPriceService.Price> edit(@PathVariable long id,@RequestBody AwsPriceService.Write body) {
        return new Data<>(prices.write(id,body,"user:"+LoginUser.required().userId()));
    }
}
