package com.bbbond.dshapp.token

import com.bbbond.dshapp.R
import com.bbbond.dshapp.localization.AppStrings

/// 校验分类的用户文案，与 docs/shared/validation-and-invalidation.md 一致。
object ValidationMessages {
    fun text(kind: ValidationResultKind): String = when (kind) {
        ValidationResultKind.reachable -> AppStrings.get(R.string.validation_messages_validation_successful)
        ValidationResultKind.rejected -> AppStrings.get(R.string.validation_messages_cannot_sign_in_to_dsh_web_the)
        ValidationResultKind.blocked -> AppStrings.get(R.string.validation_messages_access_denied_by_host_origin_checks_or)
        ValidationResultKind.notFound -> AppStrings.get(R.string.validation_messages_invalid_address_check_the_path_prefix_including)
        ValidationResultKind.untrustedTls -> AppStrings.get(R.string.validation_messages_the_certificate_is_not_trusted_configure_a)
        ValidationResultKind.networkUnreachable -> AppStrings.get(R.string.validation_messages_network_unreachable_check_the_address_and_your)
        ValidationResultKind.invalidUrl -> AppStrings.get(R.string.validation_messages_invalid_address_paste_the_complete_dsh_web)
    }
}
