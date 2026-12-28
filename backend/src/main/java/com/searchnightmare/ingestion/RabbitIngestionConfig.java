package com.searchnightmare.ingestion;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class RabbitIngestionConfig {

    public static final String EXCHANGE = "search-nightmare.exchange";
    public static final String BATCH_QUEUE = "ingestion.batches.queue";
    public static final String BATCH_ROUTING_KEY = "ingestion.batch";

    public static final String DLX_EXCHANGE = "search-nightmare.dlx";
    public static final String DLQ_QUEUE = "ingestion.dlq";
    public static final String DLQ_ROUTING_KEY = "ingestion.dlq";

    @Bean
    public DirectExchange ingestionExchange() {
        return new DirectExchange(EXCHANGE, true, false);
    }

    @Bean
    public DirectExchange deadLetterExchange() {
        return new DirectExchange(DLX_EXCHANGE, true, false);
    }

    @Bean
    public Queue ingestionBatchQueue() {
        return QueueBuilder.durable(BATCH_QUEUE)
                .withArgument("x-dead-letter-exchange", DLX_EXCHANGE)
                .withArgument("x-dead-letter-routing-key", DLQ_ROUTING_KEY)
                .build();
    }

    @Bean
    public Queue ingestionDlq() {
        return QueueBuilder.durable(DLQ_QUEUE).build();
    }

    @Bean
    public Binding batchBinding(Queue ingestionBatchQueue, DirectExchange ingestionExchange) {
        return BindingBuilder.bind(ingestionBatchQueue).to(ingestionExchange).with(BATCH_ROUTING_KEY);
    }

    @Bean
    public Binding dlqBinding(Queue ingestionDlq, DirectExchange deadLetterExchange) {
        return BindingBuilder.bind(ingestionDlq).to(deadLetterExchange).with(DLQ_ROUTING_KEY);
    }

    @Bean
    public Jackson2JsonMessageConverter jackson2JsonMessageConverter() {
        return new Jackson2JsonMessageConverter();
    }

    @Bean
    public RabbitAdmin rabbitAdmin(ConnectionFactory connectionFactory) {
        RabbitAdmin admin = new RabbitAdmin(connectionFactory);
        admin.setAutoStartup(false);
        return admin;
    }

    @Bean
    public RabbitTemplate rabbitTemplate(ConnectionFactory connectionFactory,
                                         Jackson2JsonMessageConverter converter) {
        RabbitTemplate template = new RabbitTemplate(connectionFactory);
        template.setMessageConverter(converter);
        return template;
    }
}
