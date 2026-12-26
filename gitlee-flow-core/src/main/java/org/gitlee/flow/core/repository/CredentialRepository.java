package org.gitlee.flow.core.repository;
import java.util.*;
import org.gitlee.flow.core.model.Credential;
import org.springframework.data.jpa.repository.JpaRepository;
public interface CredentialRepository extends JpaRepository<Credential,String>{
    Optional<Credential> findByName(String name);
    List<Credential> findAllByOrderByCreateDateAsc();
}
