package com.example.smsgateway.smpp;

import com.example.smsgateway.config.SmppProperties;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jsmpp.bean.BindType;
import org.jsmpp.bean.NumberingPlanIndicator;
import org.jsmpp.bean.TypeOfNumber;
import org.jsmpp.extra.SessionState;
import org.jsmpp.session.BindParameter;
import org.jsmpp.session.SMPPSession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/**
 * Owns a single SMPP bind: connects on startup, keeps it alive with enquire_link and
 * reconnects with exponential backoff whenever the session closes.
 */
public abstract class SmppSessionManager implements SmartLifecycle {

    protected final Logger log = LoggerFactory.getLogger(getClass());

    protected final SmppProperties properties;
    private final SmppProperties.Credentials credentials;
    private final BindType bindType;
    private final String name;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean reconnectScheduled = new AtomicBoolean(false);
    private ScheduledExecutorService scheduler;
    private volatile SMPPSession session;
    private volatile Duration currentDelay;

    protected SmppSessionManager(SmppProperties properties, SmppProperties.Credentials credentials,
                                 BindType bindType, String name) {
        this.properties = properties;
        this.credentials = credentials;
        this.bindType = bindType;
        this.name = name;
        this.currentDelay = properties.reconnectDelay();
    }

    /** Hook to attach listeners before binding (e.g. the receiver's deliver_sm listener). */
    protected void configure(SMPPSession session) {
    }

    @Override
    public void start() {
        if (running.compareAndSet(false, true)) {
            scheduler = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().name("smpp-" + name).daemon().factory());
            scheduleConnect(Duration.ZERO);
        }
    }

    @Override
    public void stop() {
        if (running.compareAndSet(true, false)) {
            scheduler.shutdownNow();
            SMPPSession s = session;
            session = null;
            if (s != null) {
                log.info("[{}] unbinding", name);
                s.unbindAndClose();
            }
        }
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    public boolean isBound() {
        SMPPSession s = session;
        return s != null && s.getSessionState().isBound();
    }

    public SessionState state() {
        SMPPSession s = session;
        return s == null ? SessionState.CLOSED : s.getSessionState();
    }

    public String systemId() {
        return credentials.systemId();
    }

    protected SMPPSession session() {
        return session;
    }

    private void scheduleConnect(Duration delay) {
        if (!running.get() || !reconnectScheduled.compareAndSet(false, true)) {
            return;
        }
        scheduler.schedule(this::connect, delay.toMillis(), TimeUnit.MILLISECONDS);
    }

    private void connect() {
        reconnectScheduled.set(false);
        if (!running.get()) {
            return;
        }
        SMPPSession s = new SMPPSession();
        try {
            s.setEnquireLinkTimer((int) properties.enquireLinkInterval().toMillis());
            s.setTransactionTimer(properties.transactionTimeout().toMillis());
            configure(s);
            BindParameter bind = new BindParameter(bindType, credentials.systemId(), credentials.password(),
                    credentials.systemType(), TypeOfNumber.UNKNOWN, NumberingPlanIndicator.UNKNOWN, null);
            log.info("[{}] binding {} as {} to {}:{}", name, bindType, credentials.systemId(),
                    properties.host(), properties.port());
            s.connectAndBind(properties.host(), properties.port(), bind, properties.bindTimeout().toMillis());

            session = s;
            s.addSessionStateListener((newState, oldState, source) -> {
                log.info("[{}] session state {} -> {}", name, oldState, newState);
                if (newState == SessionState.CLOSED && source == session) {
                    session = null;
                    scheduleConnect(currentDelay);
                }
            });
            if (!s.getSessionState().isBound()) {
                // closed between bind and listener registration
                session = null;
                scheduleConnect(currentDelay);
                return;
            }
            currentDelay = properties.reconnectDelay();
            log.info("[{}] bound, session id {}", name, s.getSessionId());
        } catch (Exception e) {
            log.warn("[{}] bind failed: {}. Retrying in {}", name, e.toString(), currentDelay);
            s.close();
            Duration delay = currentDelay;
            Duration next = currentDelay.multipliedBy(2);
            currentDelay = next.compareTo(properties.reconnectMaxDelay()) > 0 ? properties.reconnectMaxDelay() : next;
            scheduleConnect(delay);
        }
    }
}
