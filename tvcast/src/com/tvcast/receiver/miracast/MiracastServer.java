package com.tvcast.receiver.miracast;

import com.tvcast.receiver.AppLog;

/** Owns the Miracast session initiator plus the RTP receiver / decoder pipeline. */
public final class MiracastServer {

    public interface StateListener {
        void onMiracastState(String state);

        /** A source joined the P2P group; the UI should ask the user before accepting. */
        default void onConnectionRequest(String peerAddress) {
        }
    }

    private final RtpReceiver.SurfaceProvider surfaceProvider;
    private final StateListener stateListener;

    private WfdSession session;
    private RtpReceiver rtp;
    private MiracastVideoRenderer renderer;
    private MiracastAudioPlayer audio;
    private volatile boolean running;
    private volatile boolean accepted;
    private String pendingPeer;

    public MiracastServer(RtpReceiver.SurfaceProvider surfaceProvider, StateListener stateListener) {
        this.surfaceProvider = surfaceProvider;
        this.stateListener = stateListener;
    }

    public boolean isRunning() {
        return running;
    }

    public void start() {
        if (running) {
            return;
        }
        running = true;
        renderer = new MiracastVideoRenderer(surfaceProvider);
        audio = new MiracastAudioPlayer();
        notifyState("WAITING");
        AppLog.i("Miracast", "Miracast sink started (waiting for P2P source)");
    }

    /** Called when a source joined our P2P group. */
    public void onPeerConnected(String peerAddress) {
        if (!running) {
            return;
        }
        pendingPeer = peerAddress;
        AppLog.i("Miracast", "peer connected " + peerAddress);
        notifyState("CONNECTING");
        if (stateListener != null) {
            stateListener.onConnectionRequest(peerAddress);
        }
        // fall back to auto-accept so a missed dialog never blocks the session
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                if (running && !accepted) {
                    AppLog.i("Miracast", "auto-accepting connection");
                    accept();
                }
            }
        }, 6000);
    }

    /** User accepted the connection: dial the source and run the WFD session. */
    public void accept() {
        accepted = true;
        startSession();
    }

    /** User rejected: tear the session down. */
    public void reject() {
        accepted = false;
        stopSession();
        notifyState("WAITING");
    }

    private void startSession() {
        if (!running || session != null) {
            return;
        }
        session = new WfdSession(new WfdSession.Listener() {
            @Override
            public void onSessionStarted(String peerAddress) {
                notifyState("SESSION");
            }

            @Override
            public void onStreamStart(int rtpPort) {
                startRtp(rtpPort);
                notifyState("STREAMING");
            }

            @Override
            public void onStreamStop() {
                stopRtp();
                notifyState("WAITING");
            }

            @Override
            public void onSessionFailed(String reason) {
                AppLog.w("Miracast", "session failed: " + reason);
            }
        });
        session.start();
    }

    private void startRtp(int port) {
        if (rtp != null && rtp.isRunning()) {
            return;
        }
        rtp = new RtpReceiver(port, surfaceProvider, renderer, audio);
        rtp.start();
    }

    private void stopRtp() {
        if (rtp != null) {
            rtp.stop();
            rtp = null;
        }
    }

    private void stopSession() {
        if (session != null) {
            session.stop();
            session = null;
        }
        stopRtp();
    }

    private void notifyState(String state) {
        AppLog.i("Miracast", "state " + state);
        if (stateListener != null) {
            stateListener.onMiracastState(state);
        }
    }

    public void stop() {
        running = false;
        stopSession();
        if (renderer != null) {
            renderer.release();
            renderer = null;
        }
        if (audio != null) {
            audio.release();
            audio = null;
        }
        notifyState("STOPPED");
        AppLog.i("Miracast", "Miracast sink stopped");
    }
}
