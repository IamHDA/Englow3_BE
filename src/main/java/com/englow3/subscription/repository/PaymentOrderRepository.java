package com.englow3.subscription.repository;

import java.util.*;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;
import com.englow3.subscription.entity.PaymentOrder;

public interface PaymentOrderRepository extends JpaRepository<PaymentOrder, UUID> {
    Optional<PaymentOrder> findByUserIdAndClientKey(UUID userId, UUID clientKey);

    List<PaymentOrder> findTop20ByUserIdOrderByCreatedAtDesc(UUID userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from PaymentOrder o where o.id=:id")
    Optional<PaymentOrder> lock(@Param("id") UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from PaymentOrder o where o.orderCode=:code")
    Optional<PaymentOrder> lockCode(@Param("code") long code);

    @Query(value = "select cast(pg_advisory_xact_lock(hashtextextended(:user,42)) as text)", nativeQuery = true)
    String lockUser(@Param("user") String user);
}
