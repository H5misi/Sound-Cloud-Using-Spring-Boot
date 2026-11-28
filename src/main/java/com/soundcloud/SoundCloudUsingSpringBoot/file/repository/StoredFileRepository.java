package com.soundcloud.SoundCloudUsingSpringBoot.file.repository;

import org.springframework.data.jpa.repository.JpaRepository;

import com.soundcloud.SoundCloudUsingSpringBoot.file.entity.StoredFile;



public interface StoredFileRepository extends JpaRepository<StoredFile, Long> {

}
