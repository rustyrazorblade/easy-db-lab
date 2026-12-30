package com.rustyrazorblade.easydblab.configuration.eks

import com.rustyrazorblade.easydblab.providers.aws.AWSPolicy
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The IAM policies EKS setup offers, and the role names the EKS policy grants. */
class AwsEksPolicyTest {
    private val policies = AWSPolicy.UserIAM.load("123456789012", AWSPolicy.UserIAM.EKS_SETUP_NAMES)

    @Test
    fun `EKS setup offers the EC2, IAM and EKS policies, with the account id filled in`() {
        assertThat(policies.map { it.name }).containsExactly("EasyDBLabEC2", "EasyDBLabIAM", "EasyDBLabEKS")
        assertThat(policies).allSatisfy { assertThat(it.body).doesNotContain("__ACCOUNT_ID__") }
    }

    @Test
    fun `the EKS policy grants the roles named with the EKS role prefix`() {
        val eks = policies.single { it.name == AWSPolicy.UserIAM.EKS_POLICY }

        assertThat(eks.body).contains("arn:aws:iam::123456789012:role/${EksConstants.ROLE_NAME_PREFIX}*")
    }
}
