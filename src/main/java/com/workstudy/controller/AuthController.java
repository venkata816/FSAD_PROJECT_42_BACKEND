package com.workstudy.controller;

import com.workstudy.dto.GoogleAuthRequest;
import com.workstudy.dto.LoginRequest;
import com.workstudy.dto.LoginResponse;
import com.workstudy.dto.RegisterRequest;
import com.workstudy.entity.OtpToken;
import com.workstudy.entity.User;
import com.workstudy.security.JwtUtil;
import com.workstudy.service.CaptchaService;
import com.workstudy.service.OtpService;
import com.workstudy.service.UserService;
import com.workstudy.repository.UserRepository;

import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

import java.util.Collections;
import java.util.Map;

import com.google.api.client.googleapis.auth.oauth2.GoogleIdToken;
import com.google.api.client.googleapis.auth.oauth2.GoogleIdTokenVerifier;
import com.google.api.client.http.javanet.NetHttpTransport;
import com.google.api.client.json.gson.GsonFactory;

@RestController
@RequestMapping("/api/auth")
@CrossOrigin(origins = "*")
@Slf4j
public class AuthController {

    private final AuthenticationManager authenticationManager;
    private final UserService userService;
    private final JwtUtil jwtUtil;
    private final CaptchaService captchaService;
    private final OtpService otpService;
    private final UserRepository userRepository;

    public AuthController(AuthenticationManager authenticationManager,
                          UserService userService,
                          JwtUtil jwtUtil,
                          CaptchaService captchaService,
                          OtpService otpService,
                          UserRepository userRepository) {
        this.authenticationManager = authenticationManager;
        this.userService = userService;
        this.jwtUtil = jwtUtil;
        this.captchaService = captchaService;
        this.otpService = otpService;
        this.userRepository = userRepository;
    }

    @Value("${google.client.id:}")
    private String googleClientId;

    @PostMapping("/login")
    public ResponseEntity<?> login(@RequestBody LoginRequest request) {

        String mode = request.getLoginMode() != null
                ? request.getLoginMode().toUpperCase()
                : "PASSWORD";

        if ("OTP".equals(mode)) {
            return handleOtpLogin(request);
        } else {
            return handlePasswordLogin(request);
        }
    }

    private ResponseEntity<?> handlePasswordLogin(LoginRequest request) {

        if (request.getUsername() == null || request.getUsername().isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Username required"));
        }

        if (request.getPassword() == null || request.getPassword().isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Password required"));
        }

        if (!captchaService.validateCaptcha(request.getCaptchaId(), request.getCaptchaAnswer())) {
            return ResponseEntity.badRequest().body(Map.of("error", "Invalid captcha"));
        }

        try {

            Authentication authentication = authenticationManager.authenticate(
                    new UsernamePasswordAuthenticationToken(
                            request.getUsername(),
                            request.getPassword()
                    )
            );

            SecurityContextHolder.getContext().setAuthentication(authentication);

            User user = userService.findByUsername(request.getUsername());

            String token = jwtUtil.generateToken(user);

            return ResponseEntity.ok(new LoginResponse(token, user));

        } catch (Exception e) {

            return ResponseEntity.badRequest().body(
                    Map.of("error", "Invalid username or password")
            );
        }
    }

    private ResponseEntity<?> handleOtpLogin(LoginRequest request) {

        if (request.getEmail() == null) {
            return ResponseEntity.badRequest().body(
                    Map.of("error", "Email required")
            );
        }

        boolean verified = otpService.verifyOtp(
                request.getEmail(),
                request.getOtpCode(),
                OtpToken.Purpose.LOGIN
        );

        if (!verified) {
            return ResponseEntity.badRequest().body(
                    Map.of("error", "Invalid OTP")
            );
        }

        var userOpt = userRepository.findByEmail(request.getEmail());

        if (userOpt.isEmpty()) {
            return ResponseEntity.badRequest().body(
                    Map.of("error", "User not found")
            );
        }

        User user = userOpt.get();

        String token = jwtUtil.generateToken(user);

        return ResponseEntity.ok(new LoginResponse(token, user));
    }

    @PostMapping("/register/student")
    public ResponseEntity<?> registerStudent(@RequestBody RegisterRequest request) {
        return handleRegistration(request, false);
    }

    @PostMapping("/register/admin")
    public ResponseEntity<?> registerAdmin(@RequestBody RegisterRequest request) {
        return handleRegistration(request, true);
    }

    private ResponseEntity<?> handleRegistration(RegisterRequest request, boolean admin) {

        boolean valid = otpService.verifyOtp(
                request.getEmail(),
                request.getOtpCode(),
                OtpToken.Purpose.REGISTRATION
        );

        if (!valid) {
            return ResponseEntity.badRequest().body(
                    Map.of("error", "OTP invalid")
            );
        }

        User user;

        if (admin) {
            user = userService.createAdmin(request);
        } else {
            user = userService.createStudent(request);
        }

        String token = jwtUtil.generateToken(user);

        return ResponseEntity.ok(new LoginResponse(token, user));
    }

    @GetMapping("/me")
    public ResponseEntity<?> getCurrentUser(Authentication authentication) {

        User user = userService.findByUsername(authentication.getName());

        return ResponseEntity.ok(user);
    }

    @PostMapping("/google")
    public ResponseEntity<?> googleLogin(@RequestBody GoogleAuthRequest request) {

        try {

            GoogleIdTokenVerifier verifier = new GoogleIdTokenVerifier.Builder(
                    new NetHttpTransport(),
                    GsonFactory.getDefaultInstance()
            )
                    .setAudience(Collections.singletonList(googleClientId))
                    .build();

            GoogleIdToken idToken = verifier.verify(request.getIdToken());

            if (idToken == null) {
                return ResponseEntity.badRequest().body(
                        Map.of("error", "Invalid Google token")
                );
            }

            GoogleIdToken.Payload payload = idToken.getPayload();

            String email = payload.getEmail();

            var userOpt = userRepository.findByEmail(email);

            User user;

            if (userOpt.isPresent()) {

                user = userOpt.get();

            } else {

                user = new User();

                user.setEmail(email);
                user.setUsername(email.split("@")[0]);
                user.setFullName((String) payload.get("name"));
                user.setRole(User.Role.STUDENT);
                user.setActive(true);

                user = userRepository.save(user);

                log.info("Created Google user {}", email);
            }

            String token = jwtUtil.generateToken(user);

            return ResponseEntity.ok(new LoginResponse(token, user));

        } catch (Exception e) {

            log.error("Google login error", e);

            return ResponseEntity.badRequest().body(
                    Map.of("error", "Google authentication failed")
            );
        }
    }
}