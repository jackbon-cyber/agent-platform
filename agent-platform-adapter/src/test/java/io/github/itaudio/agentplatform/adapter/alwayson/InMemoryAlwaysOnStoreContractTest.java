package io.github.itaudio.agentplatform.adapter.alwayson;

import io.github.itaudio.agentplatform.adapter.alwayson.memory.InMemoryInboundEventStore;
import io.github.itaudio.agentplatform.adapter.alwayson.memory.InMemoryTurnLeaseStore;
import io.github.itaudio.agentplatform.adapter.alwayson.memory.InMemoryUserDeliveryStore;
import io.github.itaudio.agentplatform.spi.inbound.InboundEventStore;
import io.github.itaudio.agentplatform.spi.inbound.TurnLeaseStore;
import io.github.itaudio.agentplatform.spi.inbound.UserDeliveryStore;

/**
 * 内存实现与 PostgreSQL 实现共享的常驻 Agent 存储契约（内存侧）。
 */
class InMemoryAlwaysOnStoreContractTest extends AlwaysOnStoreContract {

    @Override
    protected InboundEventStore newEventStore() {
        return new InMemoryInboundEventStore();
    }

    @Override
    protected TurnLeaseStore newLeaseStore() {
        return new InMemoryTurnLeaseStore();
    }

    @Override
    protected UserDeliveryStore newDeliveryStore() {
        return new InMemoryUserDeliveryStore();
    }
}
