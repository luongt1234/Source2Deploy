package com.source2deploy.common.config;

import com.source2deploy.common.persistence.SpringTransactionAdapter;
import com.source2deploy.common.persistence.TransactionPort;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.transaction.support.TransactionTemplate;

@AutoConfiguration(afterName = "org.springframework.boot.autoconfigure.transaction.TransactionAutoConfiguration")
@ConditionalOnClass(TransactionTemplate.class)
public class ServiceBasePersistenceAutoConfiguration {

    @Bean
    @ConditionalOnBean(TransactionTemplate.class)
    @ConditionalOnMissingBean(TransactionPort.class)
    public TransactionPort transactionPort(TransactionTemplate transactionTemplate) {
        return new SpringTransactionAdapter(transactionTemplate);
    }
}
