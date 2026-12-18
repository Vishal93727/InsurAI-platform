package com.insurai.platform.portal.controller;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.http.ResponseEntity;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.insurai.platform.portal.config.JwtUtil;
import com.insurai.platform.portal.model.Employee;
import com.insurai.platform.portal.model.ForgotPasswordRequest;
import com.insurai.platform.portal.model.LoginRequest;
import com.insurai.platform.portal.model.RegisterRequest;
import com.insurai.platform.portal.repository.EmployeeRepository;
import com.insurai.platform.portal.service.AuditLogService;
import com.insurai.platform.portal.service.EmployeeService;
import com.insurai.platform.portal.service.PhoneVerificationService;
import com.insurai.platform.portal.service.PhoneVerificationService.LoginVerification;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/auth")
@RequiredArgsConstructor
public class AuthController {

    private final EmployeeService employeeService;
    private final EmployeeRepository employeeRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtUtil jwtUtil;
    private final AuditLogService auditLogService;
    private final PhoneVerificationService phoneVerificationService;

    // ================= Employee Registration =================
    @PostMapping("/register")
    public ResponseEntity<?> register(@RequestBody RegisterRequest request) {
        if (request.getPhoneNumber() == null || request.getPhoneVerificationToken() == null) {
            return ResponseEntity.badRequest().body("Verify your mobile number before registering");
        }
        if (employeeRepository.findByEmail(request.getEmail()).isPresent()) {
            return ResponseEntity.badRequest().body("Email already exists");
        }
        if (employeeRepository.findByEmployeeId(request.getEmployeeId()).isPresent()) {
            return ResponseEntity.badRequest().body("Employee ID already exists");
        }

        String phoneNumber = PhoneVerificationService.normalizePhoneNumber(request.getPhoneNumber());
        if (employeeRepository.findByPhoneNumber(phoneNumber).isPresent()) {
            return ResponseEntity.badRequest().body("Mobile number is already in use");
        }
        if (!phoneVerificationService.consumeRegistrationProof(
                request.getPhoneVerificationToken(), phoneNumber)) {
            return ResponseEntity.badRequest().body("Verify your mobile number before registering");
        }

        Employee emp = new Employee();
        emp.setEmployeeId(request.getEmployeeId());
        emp.setName(request.getName());
        emp.setEmail(request.getEmail());
        emp.setPhoneNumber(phoneNumber);
        emp.setPhoneVerified(true);
        emp.setPassword(passwordEncoder.encode(request.getPassword()));
        emp.setRole(Employee.Role.EMPLOYEE);

        employeeService.register(emp);

        // Log action
        auditLogService.logAction(
                emp.getEmployeeId(),
                emp.getName(),
                "EMPLOYEE",
                "REGISTER",
                "Employee registered successfully"
        );

        return ResponseEntity.ok("Employee registered successfully");
    }

    @PostMapping("/phone-verification/send")
    public ResponseEntity<?> sendRegistrationVerificationCode(
            @RequestBody PhoneVerificationRequest request) {
        String challengeId = phoneVerificationService.sendRegistrationCode(request.phoneNumber());
        return ResponseEntity.accepted().body(Map.of("challengeId", challengeId));
    }

    @PostMapping("/phone-verification/verify")
    public ResponseEntity<?> verifyRegistrationCode(@RequestBody PhoneVerificationCodeRequest request) {
        String verificationToken = phoneVerificationService.verifyRegistrationCode(
                request.challengeId(), request.code());
        return ResponseEntity.ok(Map.of("verificationToken", verificationToken));
    }

    // ================= Employee Login =================
    @PostMapping("/login")
    public ResponseEntity<?> login(@RequestBody LoginRequest request) {
        Employee emp = null;

        if (request.getEmployeeId() != null && !request.getEmployeeId().isBlank()) {
            emp = employeeRepository.findByEmployeeId(request.getEmployeeId()).orElse(null);
        } else if (request.getEmail() != null && !request.getEmail().isBlank()) {
            emp = employeeRepository.findByEmail(request.getEmail()).orElse(null);
        }

        if (emp == null) {
            return ResponseEntity.status(404).body("User not found");
        }

        if (!passwordEncoder.matches(request.getPassword(), emp.getPassword())) {
            return ResponseEntity.status(401).body("Incorrect password");
        }

        String phoneNumber = PhoneVerificationService.normalizePhoneNumber(request.getPhoneNumber());
        boolean phoneEnrollment = !emp.isPhoneVerified() || emp.getPhoneNumber() == null;
        if (!phoneEnrollment && !phoneNumber.equals(emp.getPhoneNumber())) {
            return ResponseEntity.status(401).body("Credentials or mobile number are incorrect");
        }

        String challengeId = phoneVerificationService.sendLoginCode(
                emp.getEmail(),
                phoneNumber,
                phoneEnrollment);
        return ResponseEntity.accepted().body(Map.of(
                "verificationRequired", true,
                "challengeId", challengeId));
    }

    @PostMapping("/login/verify")
    public ResponseEntity<?> verifyLoginCode(@RequestBody PhoneVerificationCodeRequest request) {
        LoginVerification verification = phoneVerificationService.verifyLoginCode(
                request.challengeId(), request.code());
        Employee emp = employeeRepository.findByEmail(verification.email()).orElse(null);
        if (emp == null) {
            return ResponseEntity.status(401).body("The login request is no longer valid");
        }

        if (verification.phoneEnrollment()) {
            Employee existingPhoneOwner = employeeRepository.findByPhoneNumber(verification.phoneNumber())
                    .orElse(null);
            if (existingPhoneOwner != null && !existingPhoneOwner.getId().equals(emp.getId())) {
                return ResponseEntity.badRequest().body("Mobile number is already in use");
            }
            emp.setPhoneNumber(verification.phoneNumber());
            emp.setPhoneVerified(true);
            employeeRepository.save(emp);
        } else if (!emp.isPhoneVerified()
                || !verification.phoneNumber().equals(emp.getPhoneNumber())) {
            return ResponseEntity.status(401).body("The login request is no longer valid");
        }

        String token = jwtUtil.generateToken(emp.getEmail(), emp.getRole().name());

        // Log login action
        auditLogService.logAction(
                emp.getEmployeeId(),
                emp.getName(),
                "EMPLOYEE",
                "LOGIN",
                "Employee logged in"
        );

        return ResponseEntity.ok(Map.of(
                "token", token,
                "role", emp.getRole().name(),
                "name", emp.getName(),
                "employeeId", emp.getEmployeeId(),
                "id", emp.getId()
        ));
    }

    // ================= Get All Employees =================
    @GetMapping("/employees")
    public ResponseEntity<?> getAllEmployees() {
        return ResponseEntity.ok(employeeRepository.findAll());
    }

    // ================= Forgot Password =================
    @PostMapping("/forgot-password")
    public ResponseEntity<?> forgotPassword(@Valid @RequestBody ForgotPasswordRequest request) {
        Optional<Employee> optionalEmp = employeeRepository.findByEmail(request.getEmail());
        if (optionalEmp.isEmpty()) {
            return ResponseEntity.status(404).body("Email not found");
        }

        Employee emp = optionalEmp.get();
        String resetToken = UUID.randomUUID().toString();
        emp.setResetToken(resetToken);
        emp.setResetTokenExpiry(LocalDateTime.now().plusMinutes(30)); // token valid for 30 minutes
        employeeRepository.save(emp);

        employeeService.sendResetPasswordEmail(emp.getEmail(), resetToken);

        // Log forgot password action
        auditLogService.logAction(
                emp.getEmployeeId(),
                emp.getName(),
                "EMPLOYEE",
                "FORGOT_PASSWORD",
                "Requested password reset"
        );

        return ResponseEntity.ok("Reset password link sent to your email");
    }

    // ================= Reset Password =================
    @PostMapping("/reset-password/{token}")
    public ResponseEntity<?> resetPassword(
            @PathVariable("token") String token,
            @RequestBody Map<String, String> body // only expecting "newPassword"
    ) {
        Optional<Employee> optionalEmp = employeeRepository.findByResetToken(token);
        if (optionalEmp.isEmpty()) {
            return ResponseEntity.status(400).body("Invalid or expired token");
        }

        Employee emp = optionalEmp.get();

        // Check token expiry
        if (emp.getResetTokenExpiry() == null || emp.getResetTokenExpiry().isBefore(LocalDateTime.now())) {
            return ResponseEntity.status(400).body("Token has expired");
        }

        String newPassword = body.get("newPassword");
        if (newPassword == null || newPassword.isBlank()) {
            return ResponseEntity.badRequest().body("New password is required");
        }

        emp.setPassword(passwordEncoder.encode(newPassword));
        emp.setResetToken(null);
        emp.setResetTokenExpiry(null);
        employeeRepository.save(emp);

        // Log reset password action
        auditLogService.logAction(
                emp.getEmployeeId(),
                emp.getName(),
                "EMPLOYEE",
                "RESET_PASSWORD",
                "Password reset successfully"
        );

        return ResponseEntity.ok("Password reset successfully");
    }

    public record PhoneVerificationRequest(String phoneNumber) {
    }

    public record PhoneVerificationCodeRequest(String challengeId, String code) {
    }
}
