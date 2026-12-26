package org.gitlee.flow.core.service;

import java.util.List;

import org.gitlee.flow.core.model.DataSource;
import org.gitlee.flow.core.repository.DataSourceRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;

@Service
public class DataSourceService {
	
	@Autowired
	private DataSourceRepository repository;
	
	public Page<DataSource> findAll(Pageable pageable){
		return repository.findAll(pageable);
	}

	public long count(){
		return repository.count();
	}
	
	public List<DataSource> selectAll(){
		return repository.selectAll();
	}

	public DataSource get(String id){
		return repository.getReferenceById(id);
	}
	
	public DataSource save(DataSource datasource){
		return repository.saveAndFlush(datasource);
	}
	
	public void remove(String id){
		repository.deleteById(id);
	}
}
