package com.bank.transaction.messaging;

import com.bank.transaction.events.Topics;
import com.bank.transaction.events.TransferRequested;
import com.bank.transaction.service.TransactionService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * The transfer worker. One consumer per partition (concurrency = partitions), and messages are keyed
 * by source account, so transfers OUT of one account are executed one at a time, in order.
 * That also avoids optimistic-lock fights on the same balance.
 *
 * The offset is committed after this method returns (ack-mode RECORD). Crash before that and the
 * message is redelivered; processTransfer is idempotent, so that's fine.
 */
@Component
public class TransferRequestListener {

    private final TransactionService service;
    private final ObjectMapper mapper;

    public TransferRequestListener(TransactionService service, ObjectMapper mapper) {
        this.service = service;
        this.mapper = mapper;
    }

    @KafkaListener(id = "transfer-worker", topics = Topics.TRANSFER_REQUESTED,
            groupId = "transaction-service.transfer-worker",
            concurrency = "${transfers.worker.concurrency:3}")
    public void onTransferRequested(ConsumerRecord<String, String> record) throws JsonProcessingException {
        TransferRequested request = mapper.readValue(record.value(), TransferRequested.class);
        service.processTransfer(request.transactionId());
    }
}
