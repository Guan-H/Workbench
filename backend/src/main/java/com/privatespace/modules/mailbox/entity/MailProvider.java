package com.privatespace.modules.mailbox.entity;

import com.privatespace.common.exception.ApiException;

/** Fixed destinations prevent account credentials from being forwarded to arbitrary servers. */
public enum MailProvider {
    ALIBABA("alibaba", "imap.qiye.aliyun.com"),
    GMAIL("gmail", "imap.gmail.com"),
    QQ("qq", "imap.qq.com");

    private final String id;
    private final String host;

    MailProvider(String id, String host) {
        this.id = id;
        this.host = host;
    }

    public String id() {
        return id;
    }

    public String host() {
        return host;
    }

    public static MailProvider fromId(String id) {
        for (MailProvider provider : values()) {
            if (provider.id.equals(id)) return provider;
        }
        throw new ApiException(400, "MAIL_PROVIDER_INVALID", "请选择阿里邮箱、Gmail 或 QQ 邮箱。");
    }
}
