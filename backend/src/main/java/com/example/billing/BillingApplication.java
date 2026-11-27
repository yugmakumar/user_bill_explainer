package com.example.billing;

import java.time.Clock;
import java.time.ZoneId;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class BillingApplication {

	@Bean
	Clock billingClock(@Value("${billing.zone:Asia/Kolkata}") String zone) {
		return Clock.system(ZoneId.of(zone));
	}

	public static void main(String[] args) {
		SpringApplication.run(BillingApplication.class, args);
	}

}
