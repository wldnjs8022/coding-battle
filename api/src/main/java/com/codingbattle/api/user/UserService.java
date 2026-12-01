package com.codingbattle.api.user;

import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class UserService {

    private static final Logger log = LoggerFactory.getLogger(UserService.class);

    private final UserRepository userRepository;
    private final TransactionTemplate newTransaction;

    public UserService(UserRepository userRepository, PlatformTransactionManager transactionManager) {
        this.userRepository = userRepository;
        // 조회와 INSERT를 각각 독립된 트랜잭션(REQUIRES_NEW)으로 실행한다. 누가 바깥에서 트랜잭션을 열고 불러도 마찬가지다.
        // 이유 1: UNIQUE 위반으로 실패한 INSERT는 그 트랜잭션을 롤백 전용으로 만든다. 바깥 트랜잭션에 섞여 있으면
        //         바깥 트랜잭션까지 커밋할 수 없게 된다.
        // 이유 2: MySQL의 기본 격리 수준(REPEATABLE READ)에서는 한 트랜잭션 안에서 다시 읽어도 처음 읽을 때의 스냅숏이
        //         보인다. 같은 트랜잭션에서 다시 읽으면 다른 요청이 방금 커밋한 행을 보지 못한다.
        // 대신 바깥 트랜잭션 안에서 부르면 그 트랜잭션을 잠시 멈추고 DB 커넥션을 하나 더 쓴다.
        this.newTransaction = new TransactionTemplate(transactionManager);
        this.newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * 닉네임으로 사용자를 찾고, 없으면 만든다. 닉네임은 대소문자를 가리지 않으므로 "Jiwon"으로 만든 뒤
     * "jiwon"으로 로그인해도 같은 사용자이고, 처음 쓴 "Jiwon"이 그대로 남는다.
     */
    public User findOrCreate(String nickname) {
        Optional<User> existing = findByNickname(nickname);
        if (existing.isPresent()) {
            return existing.get();
        }
        try {
            return newTransaction.execute(status -> userRepository.saveAndFlush(new User(nickname)));
        } catch (DataIntegrityViolationException e) {
            // 같은 새 닉네임으로 요청 두 개가 동시에 오면 둘 다 위의 조회에서 못 찾고 INSERT를 시도한다.
            // UNIQUE 키 때문에 한쪽만 성공하고, 진 쪽은 여기로 온다. 진 쪽의 트랜잭션은 이미 롤백됐으니
            // 새 트랜잭션에서 이긴 쪽이 만든 행을 다시 읽는다. 행이 없다면 다른 제약 위반이므로 그대로 던진다.
            User createdByOther = findByNickname(nickname).orElseThrow(() -> e);
            log.info("Nickname '{}' was just created by a concurrent request; using that user", nickname);
            return createdByOther;
        }
    }

    private Optional<User> findByNickname(String nickname) {
        return newTransaction.execute(status -> userRepository.findByNickname(nickname));
    }
}
