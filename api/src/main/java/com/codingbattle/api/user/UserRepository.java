package com.codingbattle.api.user;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface UserRepository extends JpaRepository<User, Long> {

    /** 열의 콜레이션(utf8mb4_0900_ai_ci) 덕분에 대소문자를 가리지 않고 찾는다. */
    Optional<User> findByNickname(String nickname);
}
