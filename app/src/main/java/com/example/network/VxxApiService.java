package com.example.network;

import com.example.model.BackendModels;

import okhttp3.MultipartBody;
import okhttp3.RequestBody;
import retrofit2.Call;
import retrofit2.http.Body;
import retrofit2.http.GET;
import retrofit2.http.Multipart;
import retrofit2.http.POST;
import retrofit2.http.Part;
import retrofit2.http.Path;
import retrofit2.http.Query;

public interface VxxApiService {

    @GET("api/health")
    Call<BackendModels.HealthResponse> getHealth();

    @POST("api/pair")
    Call<BackendModels.PairResponse> pairDevice(@Body BackendModels.PairRequest request);

    @GET("api/devices")
    Call<BackendModels.DevicesResponse> getDevices();

    @POST("api/devices/{deviceId}/select")
    Call<BackendModels.GenericResponse> selectDevice(@Path("deviceId") String deviceId);

    @POST("api/devices/{deviceId}/revoke")
    Call<BackendModels.GenericResponse> revokeSpecificDevice(@Path("deviceId") String deviceId);

    @POST("api/device/revoke")
    Call<BackendModels.GenericResponse> revokeDevice();

    @GET("api/transfers/history")
    Call<BackendModels.ServerHistoryResponse> getServerTransferHistory(@Query("limit") int limit);

    @GET("api/telegram/status")
    Call<BackendModels.HealthResponse> getTelegramStatus();

    @POST("api/proxy/configure")
    Call<BackendModels.GenericResponse> configureProxy(@Body BackendModels.ProxyConfigRequest request);

    @POST("api/proxy/test")
    Call<BackendModels.GenericResponse> testProxy();

    @POST("api/index/sync")
    Call<BackendModels.GenericResponse> syncPermittedIndex(@Body BackendModels.IndexSyncRequest request);

    @GET("api/commands/pending")
    Call<BackendModels.PendingCommandsResponse> getPendingCommands(@Query("deviceId") String deviceId);

    @POST("api/commands/respond")
    Call<BackendModels.GenericResponse> respondToCommand(@Body BackendModels.CommandApprovalRequest request);

    @Multipart
    @POST("api/files/upload")
    Call<BackendModels.UploadResponse> uploadFileToTelegram(
            @Part MultipartBody.Part file,
            @Part("fileName") RequestBody fileName,
            @Part("caption") RequestBody caption,
            @Part("commandId") RequestBody commandId,
            @Part("fileId") RequestBody fileId
    );
}
