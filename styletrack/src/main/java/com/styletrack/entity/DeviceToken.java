package com.styletrack.entity;
import jakarta.persistence.*;
import lombok.*;
@Entity @Table(name="device_tokens") @Getter @Setter @NoArgsConstructor
public class DeviceToken {
 @Id @Column(length=512) private String token;
 @Column(nullable=false) private Long userId;
}
