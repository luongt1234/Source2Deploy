package com.source2deploy.deploymentservice.infrastructure.persistence;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.deploymentservice.domain.model.ReleaseGroup;
import com.source2deploy.deploymentservice.domain.model.RuntimeReport;
import com.source2deploy.event.manifest.GroupRolloutEvent;
import com.source2deploy.event.runtime.GroupRuntimeAlert;
import com.source2deploy.event.runtime.GroupRuntimeSample;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.util.TreeMap;
import java.util.UUID;

@Repository
public class ReleaseRuntimeStore {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final ReleaseStore releases;

    public ReleaseRuntimeStore(JdbcTemplate db, ObjectMapper json, ReleaseStore releases) {
        this.db = db;
        this.json = json;
        this.releases = releases;
    }

    public void sample(UUID eventId, GroupRuntimeSample sample) throws JsonProcessingException {
        UUID id = sample.releaseGroupId();
        if (!releases.matchesCommand(sample.commandId(),id,sample.manifestVersion(),
                sample.projectId(),sample.environment())) return;
        var children = releases.children(id);
        if (children.size()!=sample.services().size() || children.stream().anyMatch(child -> {
            var service = sample.services().get(child.serviceKey());
            return service==null || !"BUILD_SUCCEEDED".equals(child.status()) || !child.image().equals(service.image());
        })) return;
        int inserted = db.update("""
                insert into release_runtime_samples(event_id,release_group_id,sampled_until,sample)
                values (?,?,?,?::jsonb) on conflict do nothing
                """,eventId,id,Timestamp.from(sample.until()),json.writeValueAsString(sample));
        if (inserted==1) db.update("""
                delete from release_runtime_samples where release_group_id=? and sampled_until <=
                  (select sampled_until from release_runtime_samples where release_group_id=?
                   order by sampled_until desc offset 240 limit 1)
                """,id,id);
    }

    public void alert(GroupRuntimeAlert alert) throws JsonProcessingException {
        if (!releases.matchesCommand(alert.commandId(),alert.releaseGroupId(),alert.manifestVersion(),
                alert.projectId(),alert.environment())) return;
        db.update("""
                insert into release_runtime_alerts(release_group_id,reason,alert) values (?,?,?::jsonb)
                on conflict do nothing
                """,alert.releaseGroupId(),alert.reason().name(),json.writeValueAsString(alert));
    }

    public RuntimeReport report(ReleaseGroup group, String key, int limit) {
        var samples = db.query("""
                select sample from release_runtime_samples where release_group_id=?
                order by sampled_until desc limit ?
                """,(rs,i) -> RuntimeReport.Frame.from(read(rs.getString(1),GroupRuntimeSample.class),key),
                group.id(),limit);
        var alerts = db.query("""
                select alert from release_runtime_alerts where release_group_id=? order by reason
                """,(rs,i) -> read(rs.getString(1),GroupRuntimeAlert.class),group.id());
        var history = db.query("""
                select r.progress,r.occurred_at from release_rollout r
                join release_groups g on g.id=r.release_group_id join deployments d on d.id=g.coordinator_id
                where d.project_id=? and d.environment=? and d.created_by=? and d.repository_url=?
                and r.progress->>'phase' in ('HEALTHY','ROLLED_BACK','ROLLBACK_FAILED')
                and (?::text is null or jsonb_exists(r.progress->'services',?))
                order by coalesce(r.occurred_at,g.created_at) desc,g.id limit ?
                """,(rs,i) -> {
                    var progress = read(rs.getString(1),GroupRolloutEvent.class);
                    var images = new TreeMap<String,String>();
                    var before = new TreeMap<String,String>();
                    progress.services().forEach((service,state) -> {
                        if (key==null || key.equals(service)) images.put(service,state.image());
                    });
                    if (progress.previous()!=null) progress.previous().images().forEach((service,image) -> {
                        if (key==null || key.equals(service)) before.put(service,image);
                    });
                    var at = rs.getTimestamp(2);
                    return new RuntimeReport.Change(progress.releaseGroupId(),at==null ? null : at.toInstant(),
                            progress.phase(),images,before);
                },group.projectId(),group.environment(),group.owner(),group.repositoryUrl(),key,key,limit);
        return new RuntimeReport(group.id(),samples,history,alerts);
    }

    private <T> T read(String raw, Class<T> type) {
        try {
            return json.readValue(raw,type);
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("Unreadable runtime record");
        }
    }
}
