package com.tvcast.receiver.dlna;

/** SCPD (service description) documents for the three UPnP services we expose. */
final class Scpd {

    private Scpd() {
    }

    private static String head(String serviceType) {
        return "<?xml version=\"1.0\" encoding=\"utf-8\"?>\r\n"
                + "<scpd xmlns=\"urn:schemas-upnp-org:service-1-0\">"
                + "<specVersion><major>1</major><minor>0</minor></specVersion>"
                + "<actionList>";
    }

    private static String tail(String serviceType) {
        return "</actionList><serviceStateTable></serviceStateTable></scpd>";
    }

    private static void action(StringBuilder sb, String name, String... args) {
        sb.append("<action><name>").append(name).append("</name>");
        if (args.length > 0) {
            sb.append("<argumentList>");
            for (String a : args) {
                String[] p = a.split("\\|");
                sb.append("<argument><name>").append(p[0]).append("</name>")
                        .append("<direction>").append(p[1]).append("</direction>")
                        .append("<relatedStateVariable>").append(p[2]).append("</relatedStateVariable>")
                        .append("</argument>");
            }
            sb.append("</argumentList>");
        }
        sb.append("</action>");
    }

    private static void variable(StringBuilder sb, String name, String type) {
        sb.append("<stateVariable sendEvents=\"no\"><name>").append(name).append("</name>")
                .append("<dataType>").append(type).append("</dataType></stateVariable>");
    }

    static String avTransport() {
        StringBuilder sb = new StringBuilder(4096);
        sb.append(head(""));
        action(sb, "SetAVTransportURI",
                "InstanceID|in|A_ARG_TYPE_InstanceID",
                "CurrentURI|in|AVTransportURI",
                "CurrentURIMetaData|in|AVTransportURIMetaData");
        action(sb, "SetNextAVTransportURI",
                "InstanceID|in|A_ARG_TYPE_InstanceID",
                "NextURI|in|NextAVTransportURI",
                "NextURIMetaData|in|NextAVTransportURIMetaData");
        action(sb, "GetMediaInfo",
                "InstanceID|in|A_ARG_TYPE_InstanceID",
                "NrTracks|out|NumberOfTracks",
                "MediaDuration|out|CurrentMediaDuration",
                "CurrentURI|out|AVTransportURI",
                "CurrentURIMetaData|out|AVTransportURIMetaData",
                "NextURI|out|NextAVTransportURI",
                "NextURIMetaData|out|NextAVTransportURIMetaData",
                "PlayMedium|out|PlaybackStorageMedium",
                "RecordMedium|out|RecordStorageMedium",
                "WriteStatus|out|RecordMediumWriteStatus");
        action(sb, "GetTransportInfo",
                "InstanceID|in|A_ARG_TYPE_InstanceID",
                "CurrentTransportState|out|TransportState",
                "CurrentTransportStatus|out|TransportStatus",
                "CurrentSpeed|out|TransportPlaySpeed");
        action(sb, "GetPositionInfo",
                "InstanceID|in|A_ARG_TYPE_InstanceID",
                "Track|out|CurrentTrack",
                "TrackDuration|out|CurrentTrackDuration",
                "TrackMetaData|out|CurrentTrackMetaData",
                "TrackURI|out|CurrentTrackURI",
                "RelTime|out|RelativeTimePosition",
                "AbsTime|out|AbsoluteTimePosition",
                "RelCount|out|RelativeCounterPosition",
                "AbsCount|out|AbsoluteCounterPosition");
        action(sb, "GetDeviceCapabilities",
                "InstanceID|in|A_ARG_TYPE_InstanceID",
                "PlayMedia|out|PossiblePlaybackStorageMedia",
                "RecMedia|out|PossibleRecordStorageMedia",
                "RecQualityModes|out|PossibleRecordQualityModes");
        action(sb, "GetTransportSettings",
                "InstanceID|in|A_ARG_TYPE_InstanceID",
                "PlayMode|out|CurrentPlayMode",
                "RecQualityMode|out|CurrentRecordQualityMode");
        action(sb, "Stop", "InstanceID|in|A_ARG_TYPE_InstanceID");
        action(sb, "Play", "InstanceID|in|A_ARG_TYPE_InstanceID", "Speed|in|TransportPlaySpeed");
        action(sb, "Pause", "InstanceID|in|A_ARG_TYPE_InstanceID");
        action(sb, "Seek",
                "InstanceID|in|A_ARG_TYPE_InstanceID",
                "Unit|in|A_ARG_TYPE_SeekMode",
                "Target|in|A_ARG_TYPE_SeekTarget");
        action(sb, "Next", "InstanceID|in|A_ARG_TYPE_InstanceID");
        action(sb, "Previous", "InstanceID|in|A_ARG_TYPE_InstanceID");
        action(sb, "GetCurrentTransportActions",
                "InstanceID|in|A_ARG_TYPE_InstanceID",
                "Actions|out|CurrentTransportActions");
        action(sb, "SetPlayMode",
                "InstanceID|in|A_ARG_TYPE_InstanceID",
                "NewPlayMode|in|CurrentPlayMode");
        sb.append("</actionList><serviceStateTable>");
        variable(sb, "TransportState", "string");
        variable(sb, "TransportStatus", "string");
        variable(sb, "PlaybackStorageMedium", "string");
        variable(sb, "RecordStorageMedium", "string");
        variable(sb, "PossiblePlaybackStorageMedia", "string");
        variable(sb, "PossibleRecordStorageMedia", "string");
        variable(sb, "CurrentPlayMode", "string");
        variable(sb, "TransportPlaySpeed", "string");
        variable(sb, "RecordMediumWriteStatus", "string");
        variable(sb, "CurrentRecordQualityMode", "string");
        variable(sb, "PossibleRecordQualityModes", "string");
        variable(sb, "NumberOfTracks", "ui4");
        variable(sb, "CurrentTrack", "ui4");
        variable(sb, "CurrentTrackDuration", "string");
        variable(sb, "CurrentMediaDuration", "string");
        variable(sb, "CurrentTrackMetaData", "string");
        variable(sb, "CurrentTrackURI", "string");
        variable(sb, "AVTransportURI", "string");
        variable(sb, "AVTransportURIMetaData", "string");
        variable(sb, "NextAVTransportURI", "string");
        variable(sb, "NextAVTransportURIMetaData", "string");
        variable(sb, "RelativeTimePosition", "string");
        variable(sb, "AbsoluteTimePosition", "string");
        variable(sb, "RelativeCounterPosition", "i4");
        variable(sb, "AbsoluteCounterPosition", "i4");
        variable(sb, "CurrentTransportActions", "string");
        variable(sb, "LastChange", "string");
        variable(sb, "A_ARG_TYPE_SeekMode", "string");
        variable(sb, "A_ARG_TYPE_SeekTarget", "string");
        variable(sb, "A_ARG_TYPE_InstanceID", "ui4");
        sb.append("</serviceStateTable></scpd>");
        return sb.toString();
    }

    static String renderingControl() {
        StringBuilder sb = new StringBuilder(2048);
        sb.append(head(""));
        action(sb, "ListPresets",
                "InstanceID|in|A_ARG_TYPE_InstanceID",
                "CurrentPresetNameList|out|PresetNameList");
        action(sb, "SelectPreset",
                "InstanceID|in|A_ARG_TYPE_InstanceID",
                "PresetName|in|A_ARG_TYPE_PresetName");
        action(sb, "GetMute",
                "InstanceID|in|A_ARG_TYPE_InstanceID",
                "Channel|in|A_ARG_TYPE_Channel",
                "CurrentMute|out|Mute");
        action(sb, "SetMute",
                "InstanceID|in|A_ARG_TYPE_InstanceID",
                "Channel|in|A_ARG_TYPE_Channel",
                "DesiredMute|in|Mute");
        action(sb, "GetVolume",
                "InstanceID|in|A_ARG_TYPE_InstanceID",
                "Channel|in|A_ARG_TYPE_Channel",
                "CurrentVolume|out|Volume");
        action(sb, "SetVolume",
                "InstanceID|in|A_ARG_TYPE_InstanceID",
                "Channel|in|A_ARG_TYPE_Channel",
                "DesiredVolume|in|Volume");
        sb.append("</actionList><serviceStateTable>");
        variable(sb, "PresetNameList", "string");
        variable(sb, "LastChange", "string");
        variable(sb, "Mute", "boolean");
        variable(sb, "Volume", "ui2");
        variable(sb, "A_ARG_TYPE_Channel", "string");
        variable(sb, "A_ARG_TYPE_InstanceID", "ui4");
        variable(sb, "A_ARG_TYPE_PresetName", "string");
        sb.append("</serviceStateTable></scpd>");
        return sb.toString();
    }

    static String connectionManager() {
        StringBuilder sb = new StringBuilder(2048);
        sb.append(head(""));
        action(sb, "GetProtocolInfo",
                "Source|out|SourceProtocolInfo",
                "Sink|out|SinkProtocolInfo");
        action(sb, "GetCurrentConnectionIDs",
                "ConnectionIDs|out|CurrentConnectionIDs");
        action(sb, "GetCurrentConnectionInfo",
                "ConnectionID|in|A_ARG_TYPE_ConnectionID",
                "RcsID|out|A_ARG_TYPE_RcsID",
                "AVTransportID|out|A_ARG_TYPE_AVTransportID",
                "ProtocolInfo|out|A_ARG_TYPE_ProtocolInfo",
                "PeerConnectionManager|out|A_ARG_TYPE_ConnectionManager",
                "PeerConnectionID|out|A_ARG_TYPE_ConnectionID",
                "Direction|out|A_ARG_TYPE_Direction",
                "Status|out|A_ARG_TYPE_ConnectionStatus");
        sb.append("</actionList><serviceStateTable>");
        variable(sb, "SourceProtocolInfo", "string");
        variable(sb, "SinkProtocolInfo", "string");
        variable(sb, "CurrentConnectionIDs", "string");
        variable(sb, "A_ARG_TYPE_ConnectionStatus", "string");
        variable(sb, "A_ARG_TYPE_ConnectionManager", "string");
        variable(sb, "A_ARG_TYPE_Direction", "string");
        variable(sb, "A_ARG_TYPE_ProtocolInfo", "string");
        variable(sb, "A_ARG_TYPE_ConnectionID", "i4");
        variable(sb, "A_ARG_TYPE_AVTransportID", "i4");
        variable(sb, "A_ARG_TYPE_RcsID", "i4");
        sb.append("</serviceStateTable></scpd>");
        return sb.toString();
    }
}
