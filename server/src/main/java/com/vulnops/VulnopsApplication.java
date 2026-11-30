package com.vulnops;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class VulnopsApplication {

  public static void main(String[] args) {
    SpringApplication.run(VulnopsApplication.class, args);
  }
}
