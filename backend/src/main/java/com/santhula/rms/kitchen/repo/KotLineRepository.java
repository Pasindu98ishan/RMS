package com.santhula.rms.kitchen.repo;

import com.santhula.rms.kitchen.domain.KotLine;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface KotLineRepository extends JpaRepository<KotLine, UUID> {

    List<KotLine> findByKotIdIn(Collection<UUID> kotIds);
}
