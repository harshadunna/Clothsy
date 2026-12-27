package org.harsha.backend;

import org.harsha.backend.config.JwtTokenProvider;
import org.harsha.backend.controller.AuthController;
import org.harsha.backend.model.User;
import org.harsha.backend.repository.UserRepository;
import org.harsha.backend.service.CartService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class SignupRoleTest {
    @Mock UserRepository users;
    @Mock PasswordEncoder encoder;
    @Mock JwtTokenProvider tokens;
    @Mock CartService carts;
    @InjectMocks AuthController controller;

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }

    @ParameterizedTest
    @ValueSource(strings = {"ADMIN", "ROLE_ADMIN"})
    void publicSignupAlwaysCreatesCustomer(String suppliedRole) throws Exception {
        User payload = new User();
        payload.setRole(suppliedRole);
        payload.setEmail("customer@example.test");
        payload.setPassword("test-input");
        when(encoder.encode(payload.getPassword())).thenReturn("encoded");
        when(users.save(any(User.class))).thenAnswer(call -> call.getArgument(0));
        when(tokens.generateToken(any())).thenReturn("issued");

        var response = controller.signup(payload).getBody();

        verify(users).save(argThat(saved -> "ROLE_CUSTOMER".equals(saved.getRole())
                && "encoded".equals(saved.getPassword())));
        verify(carts).createCart(any(User.class));
        assertNotNull(response);
        assertTrue(response.isStatus());
        assertEquals("issued", response.getJwt());
    }
}
