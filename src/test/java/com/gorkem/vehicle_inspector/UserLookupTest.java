package com.gorkem.vehicle_inspector;

import com.gorkem.vehicle_inspector.entity.User;
import com.gorkem.vehicle_inspector.exception.ResourceNotFoundException;
import com.gorkem.vehicle_inspector.repository.UserRepository;
import com.gorkem.vehicle_inspector.service.UserLookup;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class UserLookupTest {

    @Mock
    private UserRepository userRepository;

    private UserLookup service;

    @BeforeEach
    void setUp() {
        service = new UserLookup(userRepository);
    }

    @Test
    void shouldReturnUserByNormalizedEmail() {
        User user = mock(User.class);

        when(userRepository.findByEmail("individual@example.com"))
                .thenReturn(Optional.of(user));

        User result =
                service.requireUser(" INDIVIDUAL@Example.com ");

        assertSame(user, result);

        verify(userRepository)
                .findByEmail("individual@example.com");
    }

    @Test
    void shouldRejectWhenUserDoesNotExist() {
        when(userRepository.findByEmail("individual@example.com"))
                .thenReturn(Optional.empty());

        assertThrows(
                ResourceNotFoundException.class,
                () -> service.requireUser("individual@example.com")
        );
    }
}
