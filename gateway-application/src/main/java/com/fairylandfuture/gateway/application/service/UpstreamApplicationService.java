package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.application.contract.result.upstream.UpstreamResult;
import com.fairylandfuture.gateway.application.port.AuditNotes;
import com.fairylandfuture.gateway.application.publish.ConfigPublisher;
import com.fairylandfuture.gateway.common.exception.DomainException;
import com.fairylandfuture.gateway.domain.model.upstream.UpstreamDomain;
import com.fairylandfuture.gateway.domain.model.upstream.valueobject.Target;
import com.fairylandfuture.gateway.domain.repository.UpstreamRepository;
import com.fairylandfuture.gateway.domain.service.TargetPolicy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class UpstreamApplicationService {

    private final UpstreamRepository upstreams;
    private final TargetPolicy policy;
    private final ConfigPublisher publisher;
    private final AuditNotes audit;

    public List<UpstreamResult> list() {
        return upstreams.findAll().stream().map(UpstreamResult::of).toList();
    }

    public UpstreamResult get(long id) {
        return UpstreamResult.of(find(id));
    }

    private UpstreamDomain find(long id) {
        return upstreams.findById(id).orElseThrow(() -> DomainException.notFound("后端不存在:" + id));
    }

    public UpstreamResult create(String name, List<String> targets) {
        List<Target> parsed = policy.parseAll(targets);
        UpstreamDomain created = publisher.change(() -> {
            checkName(name, null);
            UpstreamDomain upstream = UpstreamDomain.create(name, parsed);
            audit.note(upstream.describe());
            return find(upstreams.add(upstream));
        });
        log.info("后端 {} 已创建,名称 {},地址 {}", created.getId(), name, parsed);
        return UpstreamResult.of(created);
    }

    public UpstreamResult update(long id, String name, List<String> targets) {
        List<Target> parsed = policy.parseAll(targets);
        UpstreamDomain updated = publisher.change(() -> {
            UpstreamDomain upstream = find(id);
            checkName(name, id);
            upstream.modify(name, parsed);
            audit.note(upstream.describe());
            upstreams.update(upstream);
            return find(id);
        });
        log.info("后端 {} 已修改,名称 {},地址 {}", id, name, parsed);
        return UpstreamResult.of(updated);
    }

    public void delete(long id) {
        publisher.change(() -> {
            audit.note(find(id).describe());
            List<String> sites = upstreams.findSiteNamesUsing(id);
            if (!sites.isEmpty()) {
                throw DomainException.conflict("后端正在被站点使用:" + String.join("、", sites));
            }
            upstreams.remove(id);
            return null;
        });
        log.info("后端 {} 已删除", id);
    }

    /**
     * exceptId 是正在修改的后端,新建时为 null。
     */
    private void checkName(String name, Long exceptId) {
        upstreams.findIdByName(name).filter(id -> !id.equals(exceptId)).ifPresent(id -> {
            throw DomainException.conflict("后端名称已存在:" + name);
        });
    }
}
