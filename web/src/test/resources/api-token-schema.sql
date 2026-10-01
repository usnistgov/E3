CREATE TABLE api_token (
    token varchar(255) NOT NULL,
    username varchar(255) NOT NULL,
    prefix varchar(255) UNIQUE,
    name varchar(255),
    created timestamp(6),
    expiry timestamp(6),
    revoked boolean NOT NULL,
    PRIMARY KEY (token, username)
);
