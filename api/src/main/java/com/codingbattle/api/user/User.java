package com.codingbattle.api.user;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

@Entity
@Table(name = "users")
public class User {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** 대소문자를 가리지 않고 유일하다. 처음 가입할 때 쓴 표기가 그대로 남는다. */
    @Column(nullable = false, length = 20)
    private String nickname;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    protected User() {
        // JPA가 쓰는 기본 생성자
    }

    public User(String nickname) {
        this.nickname = nickname;
        this.createdAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public String getNickname() {
        return nickname;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
