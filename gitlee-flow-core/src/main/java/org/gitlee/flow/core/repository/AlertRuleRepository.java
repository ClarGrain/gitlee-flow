package org.gitlee.flow.core.repository;

import java.util.List;

import org.gitlee.flow.core.model.AlertRule;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AlertRuleRepository extends JpaRepository<AlertRule, String> {

	List<AlertRule> findAllByOrderByCreateDateAsc();

	List<AlertRule> findByEnabledOrderByCreateDateAsc(String enabled);
}
