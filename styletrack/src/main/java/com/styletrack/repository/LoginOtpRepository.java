package com.styletrack.repository;

import com.styletrack.entity.LoginOtp;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface LoginOtpRepository extends JpaRepository<LoginOtp, Long> {

    /** Locks the row so parallel guesses can't get around the attempt limit. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from LoginOtp o join fetch o.user where o.challengeId = :challengeId")
    Optional<LoginOtp> lockByChallengeId(@Param("challengeId") String challengeId);

    @Modifying
    @Query("delete from LoginOtp o where o.user.id = :userId")
    void deleteAllForUser(@Param("userId") Long userId);
}
