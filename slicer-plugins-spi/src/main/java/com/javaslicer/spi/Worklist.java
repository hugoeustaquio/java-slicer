package com.javaslicer.spi;

import com.javaslicer.model.EdgeType;
import com.javaslicer.model.NodeId;

public interface Worklist {
    boolean markReachable(NodeId target, NodeId source, EdgeType edgeType, String detail);

    boolean isReachable(NodeId id);

    void addWarning(String warning);
}
