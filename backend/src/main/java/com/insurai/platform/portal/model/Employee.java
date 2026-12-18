package com.insurai.platform.portal.model;

import java.time.LocalDateTime;

import com.fasterxml.jackson.annotation.JsonIgnore;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "portal_employees")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class Employee {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // 👇 Corporate employee ID
    @Column(unique = true, nullable = false)
    private String employeeId;

    private String name;

    @Column(unique = true, nullable = false)
    private String email;

    @JsonIgnore
    @Column(name = "phone_number", unique = true, length = 16)
    private String phoneNumber;

    @JsonIgnore
    @Column(name = "phone_verified", nullable = false, columnDefinition = "boolean default false")
    private boolean phoneVerified;

    private String password;

    @Enumerated(EnumType.STRING)
    private Role role = Role.EMPLOYEE;

    private boolean active = true;

    // -------------------- Password Reset Fields --------------------
    @Column(name = "reset_token", length = 100)
    private String resetToken; // Token for resetting password

    @Column(name = "reset_token_expiry")
    private LocalDateTime resetTokenExpiry; // Token expiry timestamp

    // -------------------- Role Enum --------------------
    public enum Role {
        EMPLOYEE, HR, ADMIN
    }
}
