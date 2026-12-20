package com.mcc.webagent.agent.skill;

import io.agentscope.core.skill.AgentSkill;
import io.agentscope.core.skill.repository.AgentSkillRepository;
import io.agentscope.core.skill.repository.AgentSkillRepositoryInfo;
import io.agentscope.core.skill.repository.postgresql.PostgresSkillRepository;
import lombok.extern.slf4j.Slf4j;

import javax.sql.DataSource;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 延迟初始化的 PostgreSQL Skill 仓库包装器：
 * <ul>
 *   <li>严格关闭框架自动建表（{@code createIfNotExist=false}），表结构统一由 {@code docs/schema.sql} 管控；</li>
 *   <li>避免应用启动期或无数据源测试环境因 {@code agentscope_skills} 尚未建表而启动崩溃；</li>
 *   <li>查询操作在表未就绪时优雅降级为空列表并输出告警，写操作则显式抛出异常提示建表；只读隔离由 {@link EnabledSkillRepositoryDecorator} 保证。</li>
 * </ul>
 *
 * @author web-agent
 * @since 2026-12-19
 */
@Slf4j
public class LazyPostgresSkillRepository implements AgentSkillRepository {

    private final DataSource dataSource;
    private final String schemaName;
    private final String skillsTableName;
    private final String resourcesTableName;

    private final ReentrantLock initLock = new ReentrantLock();
    private volatile PostgresSkillRepository delegate;

    public LazyPostgresSkillRepository(
            DataSource dataSource,
            String schemaName,
            String skillsTableName,
            String resourcesTableName) {
        this.dataSource = dataSource;
        this.schemaName = (schemaName != null && !schemaName.isBlank()) ? schemaName.trim() : "public";
        this.skillsTableName = (skillsTableName != null && !skillsTableName.isBlank())
                ? skillsTableName.trim()
                : "agentscope_skills";
        this.resourcesTableName = (resourcesTableName != null && !resourcesTableName.isBlank())
                ? resourcesTableName.trim()
                : "agentscope_skill_resources";
    }

    private PostgresSkillRepository getOrInit(boolean throwOnMissing) {
        PostgresSkillRepository current = this.delegate;
        if (current != null) {
            return current;
        }
        if (dataSource == null) {
            if (throwOnMissing) {
                throw new IllegalStateException("PostgreSQL DataSource 未配置，无法操作 Skill 仓库");
            }
            return null;
        }
        initLock.lock();
        try {
            if (this.delegate != null) {
                return this.delegate;
            }
            try {
                PostgresSkillRepository built = PostgresSkillRepository.builder(dataSource)
                        .schemaName(schemaName)
                        .skillsTableName(skillsTableName)
                        .resourcesTableName(resourcesTableName)
                        .createIfNotExist(false)
                        .writeable(true)
                        .build();
                this.delegate = built;
                return built;
            } catch (RuntimeException e) {
                if (throwOnMissing) {
                    throw new IllegalStateException(
                            "初始化 PostgreSQL Skill 仓库失败（请确认已执行 docs/schema.sql 建表脚本）：" + e.getMessage(), e);
                }
                log.warn("PostgreSQL Skill 仓库尚未就绪（降级返回空 Skill 列表）：{}", e.getMessage());
                return null;
            }
        } finally {
            initLock.unlock();
        }
    }

    @Override
    public AgentSkill getSkill(String name) {
        PostgresSkillRepository repo = getOrInit(false);
        if (repo == null) {
            throw new IllegalArgumentException("Skill not found: " + name);
        }
        return repo.getSkill(name);
    }

    @Override
    public List<String> getAllSkillNames() {
        PostgresSkillRepository repo = getOrInit(false);
        if (repo == null) {
            return Collections.emptyList();
        }
        try {
            return repo.getAllSkillNames();
        } catch (RuntimeException e) {
            log.warn("读取 Skill 名称列表失败（降级返回空列表）：{}", e.getMessage());
            return Collections.emptyList();
        }
    }

    @Override
    public List<AgentSkill> getAllSkills() {
        PostgresSkillRepository repo = getOrInit(false);
        if (repo == null) {
            return Collections.emptyList();
        }
        try {
            return repo.getAllSkills();
        } catch (RuntimeException e) {
            log.warn("读取 Skill 列表失败（降级返回空列表）：{}", e.getMessage());
            return Collections.emptyList();
        }
    }

    @Override
    public boolean save(List<AgentSkill> skills, boolean force) {
        return getOrInit(true).save(skills, force);
    }

    @Override
    public boolean delete(String name) {
        return getOrInit(true).delete(name);
    }

    @Override
    public boolean skillExists(String name) {
        PostgresSkillRepository repo = getOrInit(false);
        if (repo == null) {
            return false;
        }
        try {
            return repo.skillExists(name);
        } catch (RuntimeException e) {
            log.warn("检查 Skill 是否存在失败：name={}, error={}", name, e.getMessage());
            return false;
        }
    }

    @Override
    public AgentSkillRepositoryInfo getRepositoryInfo() {
        PostgresSkillRepository repo = getOrInit(false);
        if (repo != null) {
            return repo.getRepositoryInfo();
        }
        return new AgentSkillRepositoryInfo("postgresql", schemaName + "." + skillsTableName, true);
    }

    @Override
    public String getSource() {
        PostgresSkillRepository repo = getOrInit(false);
        return repo != null ? repo.getSource() : "postgresql";
    }

    @Override
    public void setWriteable(boolean writeable) {
        PostgresSkillRepository repo = this.delegate;
        if (repo != null) {
            repo.setWriteable(writeable);
        }
    }

    @Override
    public boolean isWriteable() {
        return true;
    }

    @Override
    public void close() {
        PostgresSkillRepository repo = this.delegate;
        if (repo != null) {
            repo.close();
        }
    }
}
