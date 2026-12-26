package org.gitlee.flow.core.repository;
import java.util.Optional;
import org.gitlee.flow.core.model.ApiKey;
import org.springframework.data.jpa.repository.JpaRepository;
public interface ApiKeyRepository extends JpaRepository<ApiKey, String> {
	Optional<ApiKey> findByKeyHash(String keyHash);
}
