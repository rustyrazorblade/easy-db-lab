package com.rustyrazorblade.easydblab.providers.aws.eks

/**
 * Maps the ARN STS reports for the caller to the IAM principal an EKS access entry names.
 *
 * An access entry takes an IAM user or role ARN, never an STS session: a caller who works through
 * SSO or an assumed role is reported as `arn:aws:sts::<account>:assumed-role/<role>/<session>`, and
 * EKS refuses that. The role's ARN carries the role's path, which the session ARN does not, so the
 * path is read from IAM.
 */
object EksCallerPrincipal {
    private val assumedRole = Regex("arn:([^:]+):sts::(\\d+):assumed-role/([^/]+)/.+")

    /**
     * The principal ARN for [stsArn]: a user or role ARN as it is, and an assumed-role session as
     * its role, `arn:<partition>:iam::<account>:role<path><role>`, with the session dropped.
     *
     * @param rolePath the role's IAM path (`/` or `/aws-reserved/sso.amazonaws.com/`), read only for a session
     */
    fun toPrincipalArn(
        stsArn: String,
        rolePath: (String) -> String,
    ): String {
        val match = assumedRole.matchEntire(stsArn) ?: return stsArn
        val (partition, account, role) = match.destructured
        return "arn:$partition:iam::$account:role${rolePath(role)}$role"
    }
}
