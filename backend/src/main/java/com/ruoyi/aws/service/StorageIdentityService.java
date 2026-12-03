package com.ruoyi.aws.service;

import com.ruoyi.auth.security.LoginUser;
import com.ruoyi.aws.dto.StorageIdentityResult;
import com.ruoyi.aws.mapper.AwsStorageConfigMapper;
import com.ruoyi.aws.storage.S3ClientFactory;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Read the saved credential's actual identity; never infer a username from its access-key ID. */
@Service
public class StorageIdentityService {
    private final AwsStorageConfigMapper configs;
    private final S3ClientFactory clients;
    private final String roleName;
    StorageIdentityService(AwsStorageConfigMapper configs,S3ClientFactory clients,
            @Value("${aws.upload.batch-role-name:AwsFileCenterBatchChecksum}") String roleName){this.configs=configs;this.clients=clients;this.roleName=roleName;}

    public StorageIdentityResult identify(long id){
        if(id<1)throw StorageFailure.invalid();
        long user=LoginUser.required().userId();
        var row=configs.selectVisible(id,user,true);
        if(row==null)throw StorageFailure.missing();
        try{
            var identity=clients.callerIdentity(row,new StorageProbeVerifier.Deadline().call());
            var current=configs.selectVisible(id,user,true);
            if(current==null)throw StorageFailure.missing();
            if(!Objects.equals(row.getConfigVersion(),current.getConfigVersion())
                    || !Objects.equals(row.getAccessKeyCiphertext(),current.getAccessKeyCiphertext())
                    || !Objects.equals(row.getSecretKeyCiphertext(),current.getSecretKeyCiphertext()))return failed("CONFIGURATION_CHANGED");
            if(identity==null || identity.account()==null || !identity.account().matches("[0-9]{12}"))return failed("CONFIGURATION_ERROR");
            if(row.getVerifiedAccountId()!=null && !row.getVerifiedAccountId().equals(identity.account()))return failed("ACCOUNT_MISMATCH");
            String partition=row.getRegion().startsWith("cn-")?"aws-cn":row.getRegion().startsWith("us-gov-")?"aws-us-gov":"aws";
            String prefix="arn:"+partition+":iam::"+identity.account()+":user/";
            if(identity.arn()==null || !identity.arn().startsWith(prefix)
                    || !identity.arn().substring(prefix.length()).matches("[A-Za-z0-9_+=,.@/-]+"))return failed("IAM_USER_REQUIRED");
            return new StorageIdentityResult(true,identity.account(),identity.arn(),roleName,null);
        }catch(StorageFailure denied){throw denied;}
        catch(RuntimeException failure){return failed(StorageDependencyErrors.classify(failure));}
    }
    private StorageIdentityResult failed(String code){return new StorageIdentityResult(false,null,null,roleName,code);}
}
