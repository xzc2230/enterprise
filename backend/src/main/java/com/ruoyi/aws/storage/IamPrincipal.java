package com.ruoyi.aws.storage;

import java.util.regex.Pattern;

/** IAM's path (including its surrounding slashes) and final friendly name have independent limits. */
final class IamPrincipal {
    private static final Pattern PATH_AND_NAME=Pattern.compile("(?:[!-~]{1,510}/)?[A-Za-z0-9_+=,.@-]{1,64}");

    private IamPrincipal() {}

    static boolean matches(String arn,String partition,String account,String type) {
        if (arn==null || account==null || !account.matches("[0-9]{12}")) return false;
        String prefix="arn:"+partition+":iam::"+account+":"+type+"/";
        return arn.startsWith(prefix) && PATH_AND_NAME.matcher(arn).region(prefix.length(),arn.length()).matches();
    }
}
