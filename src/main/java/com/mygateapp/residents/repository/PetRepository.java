package com.mygateapp.residents.repository;

import com.mygateapp.residents.entity.Pet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PetRepository extends JpaRepository<Pet, UUID> {

    List<Pet> findByFlatIdOrderByCreatedAt(UUID flatId);

    Optional<Pet> findByIdAndFlatId(UUID id, UUID flatId);

    long countByFlatId(UUID flatId);
}
