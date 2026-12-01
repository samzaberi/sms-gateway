package com.example.smsgateway.support;

import java.io.IOException;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.jsmpp.SMPPConstant;
import org.jsmpp.bean.Alphabet;
import org.jsmpp.bean.BindType;
import org.jsmpp.bean.BroadcastSm;
import org.jsmpp.bean.CancelBroadcastSm;
import org.jsmpp.bean.CancelSm;
import org.jsmpp.bean.DataSm;
import org.jsmpp.bean.ESMClass;
import org.jsmpp.bean.GSMSpecificFeature;
import org.jsmpp.bean.GeneralDataCoding;
import org.jsmpp.bean.MessageMode;
import org.jsmpp.bean.MessageType;
import org.jsmpp.bean.NumberingPlanIndicator;
import org.jsmpp.bean.OptionalParameter;
import org.jsmpp.bean.QueryBroadcastSm;
import org.jsmpp.bean.QuerySm;
import org.jsmpp.bean.RegisteredDelivery;
import org.jsmpp.bean.ReplaceSm;
import org.jsmpp.bean.SubmitMulti;
import org.jsmpp.bean.SubmitSm;
import org.jsmpp.bean.TypeOfNumber;
import org.jsmpp.extra.ProcessRequestException;
import org.jsmpp.session.BindRequest;
import org.jsmpp.session.BroadcastSmResult;
import org.jsmpp.session.DataSmResult;
import org.jsmpp.session.QueryBroadcastSmResult;
import org.jsmpp.session.QuerySmResult;
import org.jsmpp.session.SMPPServerSession;
import org.jsmpp.session.SMPPServerSessionListener;
import org.jsmpp.session.ServerMessageReceiverListener;
import org.jsmpp.session.Session;
import org.jsmpp.session.SubmitMultiResult;
import org.jsmpp.session.SubmitSmResult;
import org.jsmpp.util.MessageId;

/** Minimal in-process SMSC: accepts TX/RX binds, answers submit_sm and pushes a DLR on the RX bind. */
public class SmscSimulator implements ServerMessageReceiverListener, AutoCloseable {

    public record Submitted(String messageId, String source, String destination, byte dataCoding, byte[] payload) {
    }

    private final int port;
    private final SMPPServerSessionListener listener;
    private final AtomicLong ids = new AtomicLong(1000);
    private final ScheduledExecutorService dlrExecutor = Executors.newSingleThreadScheduledExecutor();
    private final List<Submitted> submitted = new CopyOnWriteArrayList<>();
    private final List<String> binds = new CopyOnWriteArrayList<>();
    private volatile SMPPServerSession rxSession;
    private volatile boolean running = true;
    private volatile long dlrDelayMs = 200;
    private volatile String dlrStat = "DELIVRD";
    private final Queue<Integer> submitErrors = new ConcurrentLinkedQueue<>();

    public SmscSimulator() throws IOException {
        try (ServerSocket s = new ServerSocket(0)) {
            this.port = s.getLocalPort();
        }
        listener = new SMPPServerSessionListener(port);
        listener.setMessageReceiverListener(this);
        Thread.ofPlatform().daemon().name("smsc-sim-accept").start(this::acceptLoop);
    }

    public int port() { return port; }
    public List<Submitted> submitted() { return submitted; }
    public List<String> binds() { return binds; }
    public void dlrDelayMs(long ms) { this.dlrDelayMs = ms; }
    public void dlrStat(String stat) { this.dlrStat = stat; }
    public boolean rxBound() { return rxSession != null && rxSession.getSessionState().isBound(); }

    /** The next {@code count} submit_sm are answered with {@code commandStatus} instead of being accepted. */
    public void failNextSubmits(int commandStatus, int count) {
        for (int i = 0; i < count; i++) {
            submitErrors.add(commandStatus);
        }
    }

    public void clearSubmitErrors() { submitErrors.clear(); }

    private void acceptLoop() {
        while (running) {
            try {
                SMPPServerSession session = listener.accept();
                BindRequest bind = session.waitForBind(5000);
                bind.accept("sim");
                binds.add(bind.getBindType() + ":" + bind.getSystemId());
                if (bind.getBindType() == BindType.BIND_RX) {
                    rxSession = session;
                }
            } catch (Exception e) {
                if (!running) {
                    return;
                }
            }
        }
    }

    @Override
    public SubmitSmResult onAcceptSubmitSm(SubmitSm submitSm, SMPPServerSession source) throws ProcessRequestException {
        Integer error = submitErrors.poll();
        if (error != null) {
            throw new ProcessRequestException("simulated failure", error);
        }
        String id = Long.toString(ids.incrementAndGet());
        byte[] payload = submitSm.getShortMessage();
        OptionalParameter p = submitSm.getOptionalParameter(OptionalParameter.Tag.MESSAGE_PAYLOAD);
        if (p instanceof OptionalParameter.OctetString octets) {
            payload = octets.getValue();
        }
        submitted.add(new Submitted(id, submitSm.getSourceAddr(), submitSm.getDestAddress(), submitSm.getDataCoding(), payload));
        String stat = dlrStat;
        dlrExecutor.schedule(() -> sendDlr(id, submitSm, stat), dlrDelayMs, TimeUnit.MILLISECONDS);
        try {
            return new SubmitSmResult(new MessageId(id), new OptionalParameter[0]);
        } catch (Exception e) {
            throw new ProcessRequestException(e.getMessage(), SMPPConstant.STAT_ESME_RSYSERR);
        }
    }

    private void sendDlr(String id, SubmitSm submitSm, String stat) {
        String text = "id:%s sub:001 dlvrd:001 submit date:2611281200 done date:2611281201 stat:%s err:000 text:"
                .formatted(id, stat);
        try {
            rxSession.deliverShortMessage("", TypeOfNumber.INTERNATIONAL, NumberingPlanIndicator.ISDN,
                    submitSm.getDestAddress(), TypeOfNumber.UNKNOWN, NumberingPlanIndicator.UNKNOWN,
                    submitSm.getSourceAddr(),
                    new ESMClass(MessageMode.DEFAULT, MessageType.SMSC_DEL_RECEIPT, GSMSpecificFeature.DEFAULT),
                    (byte) 0, (byte) 0, new RegisteredDelivery(0), new GeneralDataCoding(Alphabet.ALPHA_DEFAULT),
                    text.getBytes(StandardCharsets.ISO_8859_1));
        } catch (Exception e) {
            throw new IllegalStateException("DLR send failed", e);
        }
    }

    @Override
    public SubmitMultiResult onAcceptSubmitMulti(SubmitMulti s, SMPPServerSession src) throws ProcessRequestException {
        throw unsupported();
    }

    @Override
    public QuerySmResult onAcceptQuerySm(QuerySm q, SMPPServerSession src) throws ProcessRequestException {
        throw unsupported();
    }

    @Override
    public void onAcceptReplaceSm(ReplaceSm r, SMPPServerSession src) throws ProcessRequestException {
        throw unsupported();
    }

    @Override
    public void onAcceptCancelSm(CancelSm c, SMPPServerSession src) throws ProcessRequestException {
        throw unsupported();
    }

    @Override
    public BroadcastSmResult onAcceptBroadcastSm(BroadcastSm b, SMPPServerSession src) throws ProcessRequestException {
        throw unsupported();
    }

    @Override
    public void onAcceptCancelBroadcastSm(CancelBroadcastSm c, SMPPServerSession src) throws ProcessRequestException {
        throw unsupported();
    }

    @Override
    public QueryBroadcastSmResult onAcceptQueryBroadcastSm(QueryBroadcastSm q, SMPPServerSession src)
            throws ProcessRequestException {
        throw unsupported();
    }

    @Override
    public DataSmResult onAcceptDataSm(DataSm dataSm, Session source) throws ProcessRequestException {
        throw unsupported();
    }

    private static ProcessRequestException unsupported() {
        return new ProcessRequestException("unsupported", SMPPConstant.STAT_ESME_RINVCMDID);
    }

    @Override
    public void close() throws IOException {
        running = false;
        dlrExecutor.shutdownNow();
        listener.close();
    }
}
