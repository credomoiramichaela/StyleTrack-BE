package com.styletrack.service;
import com.google.auth.oauth2.GoogleCredentials;
import com.google.firebase.*;
import com.google.firebase.messaging.*;
import com.styletrack.repository.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.event.*;
import org.springframework.transaction.annotation.*;
@Service @RequiredArgsConstructor @Slf4j
public class PushNotificationService {
 private final DeviceTokenRepository tokens; private final UserRepository users;
 @Value("${FIREBASE_ENABLED:false}") private boolean enabled;
 public record Event(Long userId) {}
 private synchronized FirebaseApp app() throws java.io.IOException {
  return FirebaseApp.getApps().isEmpty() ? FirebaseApp.initializeApp(FirebaseOptions.builder().setCredentials(GoogleCredentials.getApplicationDefault()).build()) : FirebaseApp.getInstance();
 }
 @TransactionalEventListener(phase=TransactionPhase.AFTER_COMMIT)
 @Transactional(propagation=Propagation.REQUIRES_NEW)
 public void send(Event event) {
  if(!enabled) return;
  try {
   if(!users.findById(event.userId()).map(u->u.isActive()).orElse(false)) return;
   FirebaseMessaging messaging=FirebaseMessaging.getInstance(app());
   for(var token:tokens.findByUserId(event.userId())) {
    try { messaging.send(Message.builder().setToken(token.getToken()).setNotification(Notification.builder().setTitle("Jonathan Hair Studio").setBody("You have a new notification.").build()).build()); }
    catch(FirebaseMessagingException e) { if(e.getMessagingErrorCode()==MessagingErrorCode.UNREGISTERED) tokens.delete(token); else log.warn("Push delivery failed: {}",e.getMessagingErrorCode()); }
   }
  } catch(Exception e) { log.warn("Push unavailable: {}",e.getClass().getSimpleName()); }
 }
}
