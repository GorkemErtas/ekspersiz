package com.gorkem.vehicle_inspector.service;

import com.gorkem.vehicle_inspector.dto.response.NotificationResponse;
import com.gorkem.vehicle_inspector.dto.response.UnreadCountResponse;
import com.gorkem.vehicle_inspector.entity.AppNotification;
import com.gorkem.vehicle_inspector.entity.User;
import com.gorkem.vehicle_inspector.exception.ResourceNotFoundException;
import com.gorkem.vehicle_inspector.repository.AppNotificationRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;

@Service
public class NotificationService {
    private final AppNotificationRepository notifications;
    private final UserLookup userLookup;
    private final Clock clock;

    public NotificationService(AppNotificationRepository notifications,
                               UserLookup userLookup, Clock clock) {
        this.notifications = notifications;
        this.userLookup = userLookup;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public List<NotificationResponse> list(String email, boolean unreadOnly) {
        User user = userLookup.requireUser(email);
        List<AppNotification> result = notifications.findVisible(user.getId(), unreadOnly,
                org.springframework.data.domain.PageRequest.of(0, 100));
        return result.stream().map(this::toResponse).toList();
    }

    @Transactional(readOnly = true)
    public UnreadCountResponse unreadCount(String email) {
        User user = userLookup.requireUser(email);
        return new UnreadCountResponse(notifications.countVisibleUnread(user.getId()));
    }

    @Transactional
    public NotificationResponse markRead(Long id, String email) {
        User user = userLookup.requireUser(email);
        AppNotification notification = notifications.findVisibleById(id, user.getId())
                .orElseThrow(() -> new ResourceNotFoundException("Bildirim bulunamadı."));
        notification.markRead(LocalDateTime.now(clock));
        return toResponse(notifications.save(notification));
    }

    @Transactional
    public void markAllRead(String email) {
        User user = userLookup.requireUser(email);
        notifications.markVisibleRead(user.getId(), LocalDateTime.now(clock));
    }

    private NotificationResponse toResponse(AppNotification notification) {
        return new NotificationResponse(notification.getId(),
                notification.getVehicle() == null ? null : notification.getVehicle().getId(),
                notification.getNotificationType(), notification.getSeverity(),
                notification.getTitle(), notification.getBody(),
                notification.getNavigationTarget(), notification.getReadAt() != null,
                notification.getCreatedAt());
    }
}
