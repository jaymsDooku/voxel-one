package dev.jayms.net.city;

/** Remote history operations used by the city dashboards. */
public interface HistoryConnection {
    boolean connected();
    int protocolVersion();
    long historyResponseRequest();
    CityHistory.Reply historyReply();
    String historyError();
    boolean historyQuery(HistoryWire.Request request);
}
