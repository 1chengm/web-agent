package com.mcc.webagent.agent.skill;

import io.agentscope.core.skill.AgentSkill;
import io.agentscope.core.skill.repository.AgentSkillRepository;
import io.agentscope.core.skill.repository.AgentSkillRepositoryInfo;

import java.util.List;
import java.util.Objects;

/**
 * 运行时只读 Skill 仓库装饰器：过滤 {@code metadata_json.enabled == false} 的已下架 Skill，
 * 保证后台秒级下架后 Task Agent、沙箱投影与 Router 立即不可见。
 *
 * @author web-agent
 * @since 2026-12-19
 */
public class EnabledSkillRepositoryDecorator implements AgentSkillRepository {

    public static final String META_ENABLED = "enabled";

    private final AgentSkillRepository delegate;

    public EnabledSkillRepositoryDecorator(AgentSkillRepository delegate) {
        this.delegate = Objects.requireNonNull(delegate, "delegate must not be null");
    }

    /**
     * 判断 Skill 是否处于启用态：缺失 {@code enabled} 字段时默认视为启用。
     */
    public static boolean isEnabled(AgentSkill skill) {
        if (skill == null) {
            return false;
        }
        Object raw = skill.getMetadataValue(META_ENABLED);
        if (raw == null) {
            return true;
        }
        if (raw instanceof Boolean b) {
            return b;
        }
        return !"false".equalsIgnoreCase(String.valueOf(raw).trim());
    }

    @Override
    public AgentSkill getSkill(String name) {
        AgentSkill skill = delegate.getSkill(name);
        if (!isEnabled(skill)) {
            throw new IllegalArgumentException("Skill is disabled: " + name);
        }
        return skill;
    }

    @Override
    public List<String> getAllSkillNames() {
        return getAllSkills().stream()
                .map(AgentSkill::getName)
                .toList();
    }

    @Override
    public List<AgentSkill> getAllSkills() {
        List<AgentSkill> all = delegate.getAllSkills();
        if (all == null || all.isEmpty()) {
            return List.of();
        }
        return all.stream()
                .filter(EnabledSkillRepositoryDecorator::isEnabled)
                .toList();
    }

    @Override
    public boolean save(List<AgentSkill> skills, boolean force) {
        throw new UnsupportedOperationException("EnabledSkillRepositoryDecorator is read-only");
    }

    @Override
    public boolean delete(String name) {
        throw new UnsupportedOperationException("EnabledSkillRepositoryDecorator is read-only");
    }

    @Override
    public boolean skillExists(String name) {
        if (!delegate.skillExists(name)) {
            return false;
        }
        try {
            return isEnabled(delegate.getSkill(name));
        } catch (RuntimeException e) {
            return false;
        }
    }

    @Override
    public AgentSkillRepositoryInfo getRepositoryInfo() {
        return delegate.getRepositoryInfo();
    }

    @Override
    public String getSource() {
        return delegate.getSource();
    }

    @Override
    public void setWriteable(boolean writeable) {
        if (writeable) {
            throw new UnsupportedOperationException("EnabledSkillRepositoryDecorator is read-only");
        }
    }

    @Override
    public boolean isWriteable() {
        return false;
    }

    @Override
    public void close() {
        // 底层仓库生命周期由 Spring Bean 容器管理，装饰器不重复关闭
    }
}
