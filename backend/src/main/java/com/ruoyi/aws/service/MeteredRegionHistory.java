package com.ruoyi.aws.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
class MeteredRegionHistory {
    private final JdbcTemplate db;
    private final ObjectMapper json;

    MeteredRegionHistory(JdbcTemplate db,ObjectMapper json) { this.db=db; this.json=json; }

    private record Binding(long version,String current,long lastWrite,JsonNode days,JsonNode receipts) {}
    private record Switch(String source,String target,long earliest,long latest) {}

    String atClose(long project,LocalDate date) {
        long cutoff=Math.multiplyExact(date.plusDays(1).toEpochDay(),86_400_000_000L);
        var binding=db.queryForObject("""
                SELECT p.binding_version,c.region,CAST(UNIX_TIMESTAMP(p.updated_at)*1000000 AS SIGNED),
                       p.meter_prior_regions,p.meter_binding_receipts
                FROM tb_storage_project p JOIN tb_aws_storage_config c ON c.id=p.storage_config_id WHERE p.id=?
                """,(r,n)->new Binding(r.getLong(1),r.getString(2),r.getLong(3),object(r.getString(4)),object(r.getString(5))),project);
        if (binding.version()==0) return calendar(binding.days(),date,binding.current());
        if (binding.lastWrite()<cutoff) return binding.current();
        // Each switch can add at most one calendar key. Equal counts prove that
        // every generation contributed its day, including V1.4.0 rollback writers.
        if (binding.days().size()==binding.version()) return calendar(binding.days(),date,binding.current());

        String region=binding.current();
        Map<Long,Switch> legacy=null;
        var anchor=binding.receipts().path("anchor");
        for (long version=binding.version();version>0;version--) {
            if (anchor.path("version").asLong(-1)==version) {
                if (!region.equals(anchor.path("region").asText())) throw StorageFailure.billingConflict();
                if (anchor.path("micros").longValue()<cutoff) return region;
                // The previous journal kept just the first source on each switch day.
                // One distinct day per generation proves complete calendar coverage.
                var prior=anchor.path("prior");
                if (prior.isObject() && prior.size()==version) return calendar(prior,date,region);
            }
            long generation=version-1;
            var receipt=binding.receipts().path(Long.toString(generation));
            Switch transition;
            if (receipt.isMissingNode()) {
                if (legacy==null) legacy=legacySwitches(project);
                transition=legacy.get(generation);
            } else {
                long time=receipt.path("micros").asLong(-1);
                transition=new Switch(receipt.path("source").asText(null),receipt.path("target").asText(null),time,time);
            }
            if (transition==null || !region.equals(transition.target()) || transition.source()==null
                    || transition.earliest()<0 || transition.latest()<transition.earliest()) throw StorageFailure.billingConflict();
            if (transition.latest()<cutoff) return region;
            if (transition.earliest()<cutoff && !region.equals(transition.source())) throw StorageFailure.billingConflict();
            region=transition.source();
        }
        return region;
    }

    private Map<Long,Switch> legacySwitches(long project) {
        // Binding permanently pins a configuration's Region. A surviving target route
        // receipt must agree. Creation and last update bound the switch; finalization
        // and later recovery can advance updated_at, so it is only an upper bound.
        var transitions=new HashMap<Long,Switch>();
        db.query("""
                SELECT CAST(t.payload->>'$.bindingVersion' AS SIGNED) AS generation,s.region,
                    IF(route.region IS NULL OR route.region=d.region,d.region,NULL),
                    CAST(UNIX_TIMESTAMP(t.created_at)*1000000 AS SIGNED),CAST(UNIX_TIMESTAMP(t.updated_at)*1000000 AS SIGNED)
                FROM tb_file_operation_task t
                LEFT JOIN tb_aws_storage_config s ON s.first_bound_at IS NOT NULL
                    AND s.id=COALESCE(t.payload->>'$.sourceStorageConfigId',t.payload->>'$.sourceConfigId')
                LEFT JOIN tb_aws_storage_config d ON d.first_bound_at IS NOT NULL
                    AND d.id=COALESCE(t.payload->>'$.targetStorageConfigId',t.payload->>'$.targetConfigId')
                LEFT JOIN tb_file_cleanup_route route ON route.storage_config_id=d.id AND route.route_generation=t.target_route_version
                WHERE t.project_id=? AND t.task_type='STORAGE_MIGRATE' AND t.result->>'$.switched'='true'
                """,r->{
                    Long generation=r.getObject(1,Long.class);
                    if (generation==null || transitions.put(generation,new Switch(r.getString(2),r.getString(3),
                            r.getLong(4),r.getLong(5)))!=null) throw StorageFailure.billingConflict();
                },project);
        return transitions;
    }

    private String calendar(JsonNode days,LocalDate date,String fallback) {
        String close=date.toString(), first=null;
        var keys=days.fieldNames();
        while (keys.hasNext()) {
            String day=keys.next();
            if (day.compareTo(close)>0 && (first==null || day.compareTo(first)<0)) first=day;
        }
        return first==null?fallback:days.get(first).asText();
    }

    private JsonNode object(String value) {
        try { return json.readTree(value); }
        catch (JsonProcessingException e) { throw StorageFailure.billingConflict(); }
    }
}
