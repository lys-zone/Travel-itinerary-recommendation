package com.travel.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.springframework.amqp.core.AcknowledgeMode;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarable;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.config.RetryInterceptorBuilder;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * RabbitMQ 统一拓扑。
 * <p>
 * 一个 topic exchange + 业务队列 + 一个死信 exchange/queue；
 * 业务队列统一绑定死信，消费失败重试后进入 travel.dlq。
 * 订单延迟队列单独声明：消息过期后死信到 order.close.queue，而不是 travel.dlq。
 */
@Configuration
@ConditionalOnProperty(prefix = "travel.mq", name = "enabled", havingValue = "true", matchIfMissing = true)
public class RabbitMQConfig {

    /**
     * 延迟队列兜底 TTL：正常情况下每条消息自己带 expiration（订单超时时间），
     * 队列级 TTL 只用于兜底，避免消息未设置过期时间时永久堆积。
     */
    private static final long ORDER_DELAY_MAX_TTL_MS = 24 * 60 * 60 * 1000L;

    @Bean
    public TopicExchange travelExchange(MqProperties properties) {
        return new TopicExchange(properties.getExchange(), true, false);
    }

    @Bean
    public DirectExchange travelDeadLetterExchange(MqProperties properties) {
        return new DirectExchange(properties.getDlx(), true, false);
    }

    @Bean
    public Queue travelDeadLetterQueue(MqProperties properties) {
        return QueueBuilder.durable(properties.getDlq()).build();
    }

    @Bean
    public Binding travelDeadLetterBinding(MqProperties properties,
                                           DirectExchange travelDeadLetterExchange,
                                           Queue travelDeadLetterQueue) {
        return BindingBuilder.bind(travelDeadLetterQueue)
                .to(travelDeadLetterExchange)
                .with(properties.getDlq());
    }

    @Bean
    public Declarables travelBusinessDeclarables(MqProperties properties, TopicExchange travelExchange) {
        List<Declarable> declarables = new ArrayList<>();
        for (String queueName : businessQueueNames(properties)) {
            Queue queue = QueueBuilder.durable(queueName)
                    .withArguments(Map.of(
                            "x-dead-letter-exchange", properties.getDlx(),
                            "x-dead-letter-routing-key", properties.getDlq()))
                    .build();
            declarables.add(queue);
            declarables.add(BindingBuilder.bind(queue).to(travelExchange).with(queueName));
        }
        return new Declarables(declarables);
    }

    @Bean
    public Queue orderDelayQueue(MqProperties properties) {
        return QueueBuilder.durable(properties.getQueues().getOrderDelay())
                .withArguments(Map.of(
                        "x-dead-letter-exchange", properties.getExchange(),
                        "x-dead-letter-routing-key", properties.getQueues().getOrderClose(),
                        "x-message-ttl", ORDER_DELAY_MAX_TTL_MS))
                .build();
    }

    @Bean
    public Binding orderDelayBinding(MqProperties properties, TopicExchange travelExchange, Queue orderDelayQueue) {
        return BindingBuilder.bind(orderDelayQueue).to(travelExchange).with(properties.getQueues().getOrderDelay());
    }

    @Bean
    public MessageConverter rabbitMessageConverter() {
        ObjectMapper mapper = new ObjectMapper();
        mapper.registerModule(new JavaTimeModule());
        mapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        return new Jackson2JsonMessageConverter(mapper);
    }

    @Bean
    public SimpleRabbitListenerContainerFactory rabbitListenerContainerFactory(
            ConnectionFactory connectionFactory) {
        SimpleRabbitListenerContainerFactory factory = new SimpleRabbitListenerContainerFactory();
        factory.setConnectionFactory(connectionFactory);
        // 消费端统一自行用 ObjectMapper 解析消息体，这里不挂 Jackson 转换器：
        // 否则格式错误的 JSON 会在进入监听方法前抛异常，手动 ack 模式下消息会一直 unacked 卡住队列
        factory.setAcknowledgeMode(AcknowledgeMode.MANUAL);
        factory.setPrefetchCount(20);
        factory.setConcurrentConsumers(2);
        factory.setMaxConcurrentConsumers(4);
        factory.setDefaultRequeueRejected(false);
        factory.setAdviceChain(RetryInterceptorBuilder.stateless()
                .maxAttempts(3)
                .backOffOptions(1_000, 2.0, 10_000)
                .build());
        return factory;
    }

    private static List<String> businessQueueNames(MqProperties properties) {
        MqProperties.Queues queues = properties.getQueues();
        return List.of(
                queues.getBehavior(),
                queues.getRecLog(),
                queues.getPoiSync(),
                queues.getPostSync(),
                queues.getNotifyComment(),
                queues.getCounterFlush(),
                // 支付链路：order.delay.queue 在 orderDelayQueue 中单独声明
                queues.getPaymentSuccess(),
                queues.getOrderClose(),
                queues.getRefundSuccess(),
                queues.getNotifyPayment(),
                queues.getReconciliation());
    }
}
