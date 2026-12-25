package org.gitlee.flow.core.repository;

import java.util.List;

import org.gitlee.flow.core.model.DataSource;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface DataSourceRepository extends JpaRepository<DataSource, String>{
	
	@Query(value = "select new DataSource(id,name) from DataSource")
	public List<DataSource> selectAll();

}
