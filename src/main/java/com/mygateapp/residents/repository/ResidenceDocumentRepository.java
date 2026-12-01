package com.mygateapp.residents.repository;

import com.mygateapp.residents.entity.ResidenceDocument;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ResidenceDocumentRepository extends JpaRepository<ResidenceDocument, UUID> {

    List<ResidenceDocument> findByMembershipIdInOrderByCreatedAt(Collection<UUID> membershipIds);

    List<ResidenceDocument> findByMembershipIdOrderByCreatedAt(UUID membershipId);
}
