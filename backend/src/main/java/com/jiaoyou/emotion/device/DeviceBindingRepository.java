package com.jiaoyou.emotion.device;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface DeviceBindingRepository extends JpaRepository<DeviceBindingEntity, Long> {
  Optional<DeviceBindingEntity> findByDevicePkAndStatus(Long devicePk, String status);
  List<DeviceBindingEntity> findByUserIdAndStatus(Long userId, String status);
}
