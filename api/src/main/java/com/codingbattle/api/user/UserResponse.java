package com.codingbattle.api.user;

public record UserResponse(long id, String nickname) {

    public static UserResponse from(User user) {
        return new UserResponse(user.getId(), user.getNickname());
    }
}
