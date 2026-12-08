package com.styletrack.repository;

import com.styletrack.entity.User;
import com.styletrack.entity.enums.Role;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface UserRepository extends JpaRepository<User, Long> {

    Optional<User> findByUsername(String username);

    List<User> findByEmailIgnoreCase(String email);

    boolean existsByUsername(String username);

    boolean existsByRoleAndActiveTrue(Role role);

    boolean existsByRoleAndActiveTrueAndIdNot(Role role, Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from User u where u.role = :role order by u.id")
    List<User> lockAccountsByRole(@Param("role") Role role);

    /** Row lock so parallel wrong passwords are all counted. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from User u where u.id = :id")
    Optional<User> findByIdForUpdate(@Param("id") Long id);

    List<User> findByRoleInAndActiveTrue(Collection<Role> roles);

    List<User> findByArchivedAtIsNotNullOrderByFullNameAsc();

    long countByArchivedAtIsNotNull();

    @Modifying(clearAutomatically = true)
    @Query("""
            update User u set u.archivedAt = :now
            where u.archivedAt is null and u.active = false and u.updatedAt < :cutoff and u.role in :roles
            """)
    int archiveInactiveBefore(@Param("cutoff") LocalDateTime cutoff, @Param("now") LocalDateTime now,
                              @Param("roles") Collection<Role> roles);
    @Query("""
        select count(u) from User u where u.archivedAt is null and u.active = false and u.updatedAt < :cutoff and u.role in :roles
        """)
    long countEligibleInactive(@Param("cutoff") LocalDateTime cutoff, @Param("roles") Collection<Role> roles);
}
