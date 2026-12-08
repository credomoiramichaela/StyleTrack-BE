package com.styletrack.repository;
import com.styletrack.entity.DeviceToken;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
public interface DeviceTokenRepository extends JpaRepository<DeviceToken,String> {
 List<DeviceToken> findByUserId(Long userId);
 void deleteByTokenAndUserId(String token,Long userId);
}
