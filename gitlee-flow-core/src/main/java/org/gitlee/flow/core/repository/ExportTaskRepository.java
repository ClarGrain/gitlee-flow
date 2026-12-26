package org.gitlee.flow.core.repository;
import org.gitlee.flow.core.model.ExportTask;
import org.springframework.data.jpa.repository.JpaRepository;
public interface ExportTaskRepository extends JpaRepository<ExportTask, String> { }
