package com.paysim.payments;

import java.io.IOException;
import java.net.ServerSocket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.github.dockerjava.api.DockerClient;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.KafkaHeaders;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.utility.DockerImageName;

import com.paysim.AbstractIntegrationTest;
import com.paysim.payments.application.OutboxRelay;
import com.paysim.payments.domain.OutboxEvent;
import com.paysim.payments.domain.OutboxEventRepository;
import com.paysim.webhooks.WebhookEndpoint;
import com.paysim.webhooks.WebhookEndpointRepository;
import com.paysim.webhooks.WebhookSecretCipher;
import com.paysim.payments.infrastructure.kafka.PaymentKafkaTopicsConfiguration;
import com.paysim.support.TestHttpClient;

import tools.jackson.databind.ObjectMapper;

import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

/**
 * Relay do outbox contra um Redpanda real (Testcontainers), com porta host
 * fixa para o cenário de indisponibilidade usar pause/unpause do mesmo
 * broker. O DB é compartilhado entre classes e o claim do relay é global
 * por id: cada teste parte do outbox vazio para ser determinístico.
 */
class OutboxRelayIntegrationTest extends AbstractIntegrationTest {

    private static final int REDPANDA_PORT = freePort();
    private static final String WEBHOOK_KEY = java.util.Base64.getEncoder()
            .encodeToString(new byte[32]);

    private static final FixedRedpanda REDPANDA = new FixedRedpanda(REDPANDA_PORT);

    static {
        REDPANDA.start();
    }

    @Autowired
    private OutboxRelay relay;

    @Autowired
    private OutboxEventRepository outboxRepository;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private KafkaTemplate<String, String> kafkaTemplate;

    @Autowired
    private WebhookEndpointRepository webhookEndpoints;

    @Autowired
    private WebhookSecretCipher webhookCipher;

    @org.springframework.test.context.DynamicPropertySource
    static void kafkaProperties(
            org.springframework.test.context.DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", () -> "localhost:" + REDPANDA_PORT);
        registry.add("spring.kafka.admin.auto-create", () -> "true");
        registry.add("paysim.kafka.authorization-listener.enabled", () -> "true");
        registry.add("paysim.webhooks.kafka.enabled", () -> "true");
        registry.add("WEBHOOK_ENCRYPTION_KEY", () -> WEBHOOK_KEY);
    }

    @BeforeEach
    void clearOutbox() {
        jdbcTemplate.update("DELETE FROM outbox_event");
    }

    @Test
    void publishesAndMarksPublishedOnlyAfterBrokerAck() throws Exception {
        UUID paymentId = UUID.randomUUID();
        OutboxEvent seeded = seed(paymentId, "payment.authorized");
        assertThat(reload(seeded.getId()).getPublishedAt()).isNull();
        assertThat(reload(seeded.getId()).getAttempts()).isZero();

        assertThat(relay.publishBatch()).isEqualTo(1);

        OutboxEvent marked = reload(seeded.getId());
        assertThat(marked.getPublishedAt()).isNotNull();
        assertThat(marked.getAttempts()).isEqualTo(1);
        assertThat(marked.getLastError()).isNull();
        assertThat(marked.getClaimedAt()).isNull();
        assertThat(marked.getClaimToken()).isNull();

        List<ConsumerRecord<String, String>> records =
                consumeUntil(Set.of(seeded.getEventId().toString()));
        ConsumerRecord<String, String> record = records.stream()
                .filter(r -> seeded.getEventId().toString().equals(eventIdOf(r)))
                .findFirst()
                .orElseThrow();
        assertThat(record.key()).isEqualTo(paymentId.toString());
        assertThat(eventIdOf(record)).isEqualTo(seeded.getEventId().toString());
        assertThat(objectMapper.readTree(record.value()).get("event_type").asText())
                .isEqualTo("payment.authorized");
        // O timestamp de log do broker não pode ser posterior à marcação:
        // o ACK (append no broker) aconteceu antes de published_at.
        assertThat(Instant.ofEpochMilli(record.timestamp()))
                .isBeforeOrEqualTo(marked.getPublishedAt().plusMillis(50));
    }

    @Test
    void publishedPaymentEventCreatesDeliveryOnlyForItsMerchantAndIsCommitted() throws Exception {
        var merchant = createMerchant("Webhook Kafka integration");
        String secret = "whsec_test-secret";
        var encrypted = webhookCipher.encrypt(secret);
        UUID endpointId = UUID.randomUUID();
        webhookEndpoints.save(new WebhookEndpoint(
                endpointId, merchant.id(), "https://merchant.example.test/events",
                Set.of("payment.authorized"), encrypted.ciphertext(), encrypted.nonce(), Instant.now()));

        UUID paymentId = UUID.randomUUID();
        OutboxEvent event = seed(paymentId, "payment.authorized", merchant.id());
        relay.publishBatch();
        assertThat(reload(event.getId()).getPublishedAt()).isNotNull();

        List<ConsumerRecord<String, String>> received = consumeUntil(Set.of(event.getEventId().toString()));
        org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(jdbcTemplate.queryForObject(
                        "select count(*) from webhook_delivery where endpoint_id=? and event_id=?",
                        Integer.class, endpointId, event.getEventId())).isEqualTo(1));
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from webhook_delivery where event_id=? and endpoint_id<>?",
                Integer.class, event.getEventId(), endpointId)).isZero();
        ConsumerRecord<String, String> consumed = received.stream()
                .filter(record -> eventIdOf(record).equals(event.getEventId().toString()))
                .findFirst()
                .orElseThrow();
        Properties adminProperties = new Properties();
        adminProperties.put("bootstrap.servers", "localhost:" + REDPANDA_PORT);
        try (AdminClient admin = AdminClient.create(adminProperties)) {
            org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
                var offsets = admin.listConsumerGroupOffsets("webhook-delivery")
                        .partitionsToOffsetAndMetadata().get(2, TimeUnit.SECONDS);
                TopicPartition partition = new TopicPartition(consumed.topic(), consumed.partition());
                assertThat(offsets).containsKey(partition);
                assertThat(offsets.get(partition).offset()).isGreaterThan(consumed.offset());
            });
        }
    }

    @Test
    void relaysAuthorizationRequestAndCommitsDuplicateWithoutReauthorizing() throws Exception {
        CreatedMerchant merchant = createMerchant("Autorização via Kafka");
        TestHttpClient.Response created = api.post("/v1/payments",
                paymentBody(1_000, "tok_kafka_authorization"),
                idempotentHeaders(merchant.apiKey(), "kafka-authorization-relay"));

        assertThat(created.status()).as(created.body()).isEqualTo(202);
        UUID paymentId = UUID.fromString(created.json().get("id").asText());
        assertThat(created.json().get("status").asText()).isEqualTo("PENDING");
        assertThat(created.header("Location")).isNotBlank();

        assertThat(relay.publishBatch()).isEqualTo(1);
        org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                assertThat(jdbcTemplate.queryForObject(
                        "select status from payment where id = ?", String.class, paymentId))
                        .isEqualTo("AUTHORIZED"));

        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from outbox_event where aggregate_id = ? "
                        + "and event_type = 'payment.authorization_requested' and published_at is not null",
                Integer.class, paymentId)).isEqualTo(1);
        String envelope = jdbcTemplate.queryForObject(
                "select payload::text from outbox_event where aggregate_id = ? "
                        + "and event_type = 'payment.authorization_requested'",
                String.class, paymentId);
        var duplicate = kafkaTemplate.send(PaymentKafkaTopicsConfiguration.AUTHORIZATION_REQUESTS_TOPIC,
                paymentId.toString(), envelope).get(5, TimeUnit.SECONDS).getRecordMetadata();
        TopicPartition partition = new TopicPartition(duplicate.topic(), duplicate.partition());
        Map<String, Object> consumerProperties = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, "localhost:" + REDPANDA_PORT,
                ConsumerConfig.GROUP_ID_CONFIG, "payments-authorization",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        try (KafkaConsumer<String, String> offsets = new KafkaConsumer<>(consumerProperties)) {
            org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                    assertThat(offsets.committed(Set.of(partition), Duration.ofSeconds(2)).get(partition))
                            .isNotNull().extracting(metadata -> metadata.offset())
                            .isEqualTo(duplicate.offset() + 1));
        }

        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from payment_processed_event where consumer = 'payments-authorization' "
                        + "and event_id = (?::jsonb->>'event_id')::uuid",
                Integer.class, envelope)).isEqualTo(1);
        PSP.verify(1, postRequestedFor(urlEqualTo("/psp/v1/authorizations"))
                .withHeader("Idempotency-Key", equalTo("auth-" + paymentId)));
    }

    @Test
    void sendsMalformedCommandToDltAndAuthorizesNextCommandOnSamePartition() throws Exception {
        CreatedMerchant merchant = createMerchant("Comando inválido via Kafka");
        TestHttpClient.Response created = api.post("/v1/payments",
                paymentBody(1_000, "tok_kafka_after_poison"),
                idempotentHeaders(merchant.apiKey(), "after-poison"));
        assertThat(created.status()).as(created.body()).isEqualTo(202);
        UUID paymentId = UUID.fromString(created.json().get("id").asText());
        String key = paymentId.toString();
        String malformedCommand = "{broken";
        String topic = PaymentKafkaTopicsConfiguration.AUTHORIZATION_REQUESTS_TOPIC;
        var poison = kafkaTemplate.send(topic, key, malformedCommand)
                .get(5, TimeUnit.SECONDS).getRecordMetadata();

        assertThat(relay.publishBatch()).isEqualTo(1);

        ConsumerRecord<String, String> deadLetter = readDeadLetter(poison.partition(), key);
        assertThat(deadLetter.value()).isEqualTo(malformedCommand);
        assertThat(ByteBuffer.wrap(deadLetter.headers()
                .lastHeader(KafkaHeaders.DLT_ORIGINAL_OFFSET).value()).getLong())
                .isEqualTo(poison.offset());
        org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                assertThat(jdbcTemplate.queryForObject(
                        "select status from payment where id = ?", String.class, paymentId))
                        .isEqualTo("AUTHORIZED"));
        PSP.verify(1, postRequestedFor(urlEqualTo("/psp/v1/authorizations"))
                .withHeader("Idempotency-Key", equalTo("auth-" + paymentId)));
    }

    private ConsumerRecord<String, String> readDeadLetter(int partition, String key) {
        Map<String, Object> properties = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, "localhost:" + REDPANDA_PORT,
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
        TopicPartition dlt = new TopicPartition("payments.authorization-requests.DLT", partition);
        Instant deadline = Instant.now().plusSeconds(15);
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(properties)) {
            consumer.assign(List.of(dlt));
            consumer.seekToBeginning(List.of(dlt));
            while (Instant.now().isBefore(deadline)) {
                for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(500))) {
                    if (key.equals(record.key())) {
                        return record;
                    }
                }
            }
        }
        throw new AssertionError("No DLT record found for " + key);
    }

    @Test
    void sendsIndeterminateAuthorizationToDltAfterRetriesAndKeepsPaymentPending() throws Exception {
        CreatedMerchant merchant = createMerchant("Resultado incerto via Kafka");
        TestHttpClient.Response created = api.post("/v1/payments",
                paymentBody(1_000, "tok_kafka_indeterminate"),
                idempotentHeaders(merchant.apiKey(), "kafka-indeterminate"));
        assertThat(created.status()).as(created.body()).isEqualTo(202);
        UUID paymentId = UUID.fromString(created.json().get("id").asText());
        String pspKey = "auth-" + paymentId;
        PSP.stubFor(post(urlEqualTo("/psp/v1/authorizations"))
                .withHeader("Idempotency-Key", equalTo(pspKey))
                .atPriority(1)
                .willReturn(json(201, authorizationBody("CAPTURED", null))));
        String envelope = jdbcTemplate.queryForObject(
                "select payload::text from outbox_event where aggregate_id = ? "
                        + "and event_type = 'payment.authorization_requested'",
                String.class, paymentId);
        String topic = PaymentKafkaTopicsConfiguration.AUTHORIZATION_REQUESTS_TOPIC;
        var original = kafkaTemplate.send(topic, paymentId.toString(), envelope)
                .get(5, TimeUnit.SECONDS).getRecordMetadata();

        ConsumerRecord<String, String> deadLetter = readDeadLetter(original.partition(), paymentId.toString());
        assertThat(deadLetter.value()).isEqualTo(envelope);
        PSP.verify(3, postRequestedFor(urlEqualTo("/psp/v1/authorizations"))
                .withHeader("Idempotency-Key", equalTo(pspKey)));
        assertThat(jdbcTemplate.queryForMap("select status, last_psp_error from payment where id = ?", paymentId))
                .containsEntry("status", "PENDING")
                .containsEntry("last_psp_error", "unexpected_psp_status");
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from payment_processed_event where event_id = (?::jsonb->>'event_id')::uuid",
                Integer.class, envelope)).isZero();
    }

    @Test
    void recoversAfterBrokerUnavailableWithoutLaterEventOvertaking() throws Exception {
        UUID paymentId = UUID.randomUUID();
        OutboxEvent first = seed(paymentId, "payment.authorized");
        OutboxEvent second = seed(paymentId, "payment.captured");

        pauseBroker();
        try {
            assertThat(relay.publishBatch()).isZero();
            OutboxEvent failedFirst = reload(first.getId());
            assertThat(failedFirst.getPublishedAt()).isNull();
            assertThat(failedFirst.getAttempts()).isGreaterThanOrEqualTo(1);
            assertThat(failedFirst.getLastError()).isNotNull();
            assertThat(failedFirst.getClaimedAt()).isNull();
            assertThat(failedFirst.getClaimToken()).isNull();

            // Nova rodada com o broker fora: só a cabeça é tentada de novo;
            // o evento seguinte do mesmo pagamento continua intocado.
            assertThat(relay.publishBatch()).isZero();
            assertThat(reload(first.getId()).getAttempts()).isGreaterThanOrEqualTo(2);
            OutboxEvent untouchedSecond = reload(second.getId());
            assertThat(untouchedSecond.getPublishedAt()).isNull();
            assertThat(untouchedSecond.getAttempts()).isZero();
        } finally {
            unpauseBroker();
        }

        publishUntilPublished(List.of(first.getId(), second.getId()), Duration.ofSeconds(30));

        assertThat(reload(first.getId()).getPublishedAt()).isNotNull();
        assertThat(reload(first.getId()).getAttempts()).isGreaterThanOrEqualTo(3);
        assertThat(reload(first.getId()).getLastError()).isNull();
        assertThat(reload(second.getId()).getPublishedAt()).isNotNull();
        assertThat(reload(second.getId()).getAttempts()).isEqualTo(1);

        List<ConsumerRecord<String, String>> records = consumeUntil(Set.of(
                first.getEventId().toString(), second.getEventId().toString()));
        assertOrdered(records, paymentId,
                List.of(first.getEventId().toString(), second.getEventId().toString()));
    }

    @Test
    void concurrentRelaysPreservePerPaymentOrder() throws Exception {
        UUID paymentA = UUID.randomUUID();
        UUID paymentB = UUID.randomUUID();

        List<OutboxEvent> a = new ArrayList<>();
        List<OutboxEvent> b = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            a.add(seed(paymentA, "payment.authorized"));
            b.add(seed(paymentB, "payment.captured"));
        }
        List<Long> ids = new ArrayList<>();
        a.forEach(e -> ids.add(e.getId()));
        b.forEach(e -> ids.add(e.getId()));

        Callable<Void> worker = () -> {
            Instant deadline = Instant.now().plus(Duration.ofSeconds(30));
            while (Instant.now().isBefore(deadline)) {
                relay.publishBatch();
                if (allPublished(ids)) {
                    return null;
                }
                Thread.sleep(20);
            }
            return null;
        };

        try (var executor = Executors.newFixedThreadPool(2)) {
            List<Future<Void>> futures = List.of(executor.submit(worker), executor.submit(worker));
            for (Future<Void> future : futures) {
                future.get(40, TimeUnit.SECONDS);
            }
        }

        assertThat(ids).allSatisfy(id -> assertThat(reload(id).getPublishedAt()).isNotNull());

        Set<String> expectedIds = new HashSet<>();
        a.forEach(e -> expectedIds.add(e.getEventId().toString()));
        b.forEach(e -> expectedIds.add(e.getEventId().toString()));
        List<ConsumerRecord<String, String>> records = consumeUntil(expectedIds);
        assertOrdered(records, paymentA,
                a.stream().map(e -> e.getEventId().toString()).toList());
        assertOrdered(records, paymentB,
                b.stream().map(e -> e.getEventId().toString()).toList());
    }

    // --- helpers ---------------------------------------------------------

    private OutboxEvent seed(UUID paymentId, String eventType) {
        return seed(paymentId, eventType, UUID.randomUUID());
    }

    private OutboxEvent seed(UUID paymentId, String eventType, UUID merchantId) {
        UUID eventId = UUID.randomUUID();
        Instant now = Instant.now();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("payment_id", paymentId.toString());
        data.put("merchant_id", merchantId.toString());
        data.put("status", eventType.substring("payment.".length()).toUpperCase());
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("event_id", eventId.toString());
        envelope.put("event_type", eventType);
        envelope.put("aggregate_type", "payment");
        envelope.put("aggregate_id", paymentId.toString());
        envelope.put("occurred_at", now.toString());
        envelope.put("schema_version", 1);
        envelope.put("data", data);
        return outboxRepository.save(OutboxEvent.pending(
                eventId, "payment", paymentId, eventType, 1, envelope, now));
    }

    private OutboxEvent reload(Long id) {
        return outboxRepository.findById(id).orElseThrow();
    }

    private boolean allPublished(Collection<Long> ids) {
        return ids.stream().allMatch(id -> reload(id).getPublishedAt() != null);
    }

    private void publishUntilPublished(Collection<Long> ids, Duration timeout)
            throws InterruptedException {
        Instant deadline = Instant.now().plus(timeout);
        while (Instant.now().isBefore(deadline)) {
            relay.publishBatch();
            if (allPublished(ids)) {
                return;
            }
            Thread.sleep(50);
        }
        fail("events not published within " + timeout + ": " + ids);
    }

    private List<ConsumerRecord<String, String>> consumeUntil(Set<String> expectedEventIds)
            throws InterruptedException {
        Properties props = new Properties();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, "localhost:" + REDPANDA_PORT);
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "outbox-relay-test-" + UUID.randomUUID());
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");

        String topic = PaymentKafkaTopicsConfiguration.EVENTS_TOPIC;
        List<ConsumerRecord<String, String>> records = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Instant deadline = Instant.now().plusSeconds(30);
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(props)) {
            List<TopicPartition> partitions = List.of();
            while (partitions.isEmpty() && Instant.now().isBefore(deadline)) {
                partitions = consumer.partitionsFor(topic).stream()
                        .map(p -> new TopicPartition(topic, p.partition()))
                        .toList();
                if (partitions.isEmpty()) {
                    Thread.sleep(100);
                }
            }
            assertThat(partitions).as("partitions of " + topic).isNotEmpty();
            consumer.assign(partitions);

            while (!seen.containsAll(expectedEventIds) && Instant.now().isBefore(deadline)) {
                for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(500))) {
                    records.add(record);
                    seen.add(eventIdOf(record));
                }
            }
        }
        assertThat(seen).as("expected event_ids received").containsAll(expectedEventIds);
        return records;
    }

    private String eventIdOf(ConsumerRecord<String, String> record) {
        return objectMapper.readTree(record.value()).get("event_id").asText();
    }

    private void assertOrdered(
            List<ConsumerRecord<String, String>> records,
            UUID paymentId,
            List<String> expectedEventIdsInOrder) {
        List<ConsumerRecord<String, String>> mine = records.stream()
                .filter(r -> paymentId.toString().equals(r.key()))
                .toList();
        assertThat(mine).as("records for payment " + paymentId).isNotEmpty();
        assertThat(mine.stream().map(ConsumerRecord::partition).collect(
                        java.util.stream.Collectors.toSet()))
                .as("all records of one payment in a single partition")
                .hasSize(1);

        Map<String, Integer> firstIndexByEventId = new HashMap<>();
        for (int i = 0; i < mine.size(); i++) {
            firstIndexByEventId.putIfAbsent(eventIdOf(mine.get(i)), i);
        }
        int previous = -1;
        for (String eventId : expectedEventIdsInOrder) {
            Integer index = firstIndexByEventId.get(eventId);
            assertThat(index).as("event %s delivered", eventId).isNotNull();
            assertThat(index).as("event %s must not overtake its predecessor", eventId)
                    .isGreaterThan(previous);
            previous = index;
        }
    }

    private void pauseBroker() {
        dockerClient().pauseContainerCmd(REDPANDA.getContainerId()).exec();
    }

    private void unpauseBroker() {
        dockerClient().unpauseContainerCmd(REDPANDA.getContainerId()).exec();
    }

    private static DockerClient dockerClient() {
        return DockerClientFactory.instance().client();
    }

    private static int freePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException ex) {
            throw new IllegalStateException("could not allocate a free port", ex);
        }
    }

    private static final class FixedRedpanda extends GenericContainer<FixedRedpanda> {

        FixedRedpanda(int hostPort) {
            super(DockerImageName.parse("redpandadata/redpanda:v26.3.2"));
            addFixedExposedPort(hostPort, 9092);
            withCommand(
                    "redpanda", "start",
                    "--mode=dev-container",
                    "--smp=1",
                    "--memory=512M",
                    "--reserve-memory=0M",
                    "--kafka-addr=PLAINTEXT://0.0.0.0:9092",
                    "--advertise-kafka-addr=PLAINTEXT://localhost:" + hostPort);
            withEnv("REDPANDA_PROTECTED_MODE", "false");
            waitingFor(Wait.forLogMessage(".*Started Kafka API server.*", 1)
                    .withStartupTimeout(Duration.ofMinutes(2)));
        }
    }
}
